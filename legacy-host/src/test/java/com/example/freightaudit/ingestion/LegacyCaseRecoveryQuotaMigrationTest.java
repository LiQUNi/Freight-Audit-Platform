package com.example.freightaudit.ingestion;

import static com.example.freightaudit.ingestion.ReconciliationRunTest.*;
import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.Json;
import com.example.freightaudit.TestMappers;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** P6-C：legacy 索赔/回款/配额 Mapper 的语句语义（幂等、CAS、行锁前置校验、日 epoch）。 */
class LegacyCaseRecoveryQuotaMigrationTest {
    @BeforeAll static void database(){ReconciliationRunTest.start();}
    @AfterAll static void stop(){ReconciliationRunTest.stop();}
    @AfterEach void clear(){org.springframework.security.core.context.SecurityContextHolder.clearContext();
        com.example.freightaudit.security.IdentityContext.clear();}

    private static void grants(JdbcTemplate admin,String role){
        admin.execute("grant select,insert,update on carrier_decision,refund_entry,shipment_result,claim_registration to "+role);
        admin.execute("grant select,insert on audit_quota_day to "+role);
        admin.execute("grant select on recovery_balance to "+role);
    }

    @Test void quotaDayEpochIsInsertedOnceAndReadBack() throws Exception {
        try(var s=scope("p6c_quota","p6c_quota")){
            var admin=new JdbcTemplate(s.owner);
            grants(admin,s.role);
            var mapper=TestMappers.p6c(s.jdbc.getDataSource()).quota();
            LocalDate day=LocalDate.of(2026,12,18);
            String epochA=UUID.randomUUID().toString(),epochB=UUID.randomUUID().toString();
            assertEquals(1,mapper.quotaInsertDay(day,epochA),"首次插入建立当日 epoch");
            assertEquals(0,mapper.quotaInsertDay(day,epochB),"重复插入不覆盖已有 epoch");
            var rows=mapper.quotaSelectEpoch(day);
            assertEquals(epochA,rows.getFirst().get("epoch"));
            assertEquals(1,admin.queryForObject("select count(*) from audit_quota_day where day=?",Integer.class,day));
            assertTrue(mapper.quotaSelectEpoch(day.plusDays(1)).isEmpty(),"缺行必须返回空集合由调用方转 UNAVAILABLE");
        }
    }

    @Test void recoveryLedgerKeepsIdempotencyAndVersionCas() throws Exception {
        try(var s=scope("p6c_recovery","p6c_recovery")){
            var admin=new JdbcTemplate(s.owner);
            grants(admin,s.role);
            login(s.access,"p6c_recovery");
            var tenant=s.access.current();
            String space=tenant.tenant();
            UUID dataset=UUID.randomUUID(),run=UUID.randomUUID(),caseId=UUID.randomUUID();
            admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,'r','PARCEL',repeat('c',64),'{}',?,?)",
                dataset,"p6c_recovery",space);
            admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date) values(?,?,'COMPLETED','test',current_date)",run,dataset);
            admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,'CN900','CNY','ANOMALY_DETECTED',8,'{}'::jsonb)",run);
            admin.update("insert into dispute_case(id,run_id,tracking_id,status) values(?,?,'CN900','DISPUTE_SENT')",caseId,run);

            var mapper=TestMappers.p6c(s.jdbc.getDataSource()).recovery();
            assertEquals(1,mapper.recoveryCases(space).size());
            assertEquals("CNY",mapper.recoveryTotals(space).getFirst().get("currency"));
            assertTrue(mapper.recoveryEntries(space).isEmpty());

            assertEquals(1,mapper.recoveryInsertDecision(caseId,space,"R-1",new BigDecimal("8.00"),new BigDecimal("0.00"),"回执","alice"),
                "首次回执写入");
            assertEquals(0,mapper.recoveryInsertDecision(caseId,space,"R-1",new BigDecimal("8.00"),new BigDecimal("0.00"),"回执","alice"),
                "on conflict do nothing 保持幂等");
            assertEquals(1,mapper.recoveryInsertRefund(UUID.randomUUID(),space,caseId,"P-1",new BigDecimal("8.00"),null,"alice","到账"),
                "首次到账写入");
            assertEquals(0,mapper.recoveryInsertRefund(UUID.randomUUID(),space,caseId,"P-1",new BigDecimal("8.00"),null,"alice","到账"),
                "同一流水号不得重复入账");
            assertEquals(new BigDecimal("0.00"),mapper.recoveryBalance(space,caseId).getFirst().get("remaining"));
            assertTrue(mapper.recoveryLockEntry(space,caseId,UUID.randomUUID(),new BigDecimal("8.00")).isEmpty(),
                "冲正前置校验只匹配未冲正且金额一致的原流水");

            UUID draftCase=UUID.randomUUID();
            admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,'CN902','CNY','ANOMALY_DETECTED',6,'{}'::jsonb)",run);
            admin.update("insert into dispute_case(id,run_id,tracking_id) values(?,?,'CN902')",draftCase,run);
            assertEquals(1,mapper.recoveryReturnDraft("缺材料",draftCase,space,0),"版本一致时退回草稿");
            assertEquals(0,mapper.recoveryReturnDraft("缺材料",draftCase,space,0),"旧版本号必须失败");
            assertEquals(1,admin.queryForObject("select version from dispute_case where id=?",Integer.class,draftCase));
        }
    }

    @Test void disputeLegacyCaseAndClaimRegistrationStayIdempotent() throws Exception {
        try(var s=scope("p6c_dispute","p6c_dispute")){
            var admin=new JdbcTemplate(s.owner);
            grants(admin,s.role);
            login(s.access,"p6c_dispute");
            var tenant=s.access.current();
            String space=tenant.tenant();
            UUID dataset=UUID.randomUUID(),run=UUID.randomUUID();
            String evidence=Json.write(Map.of("trackingId","CN901","recoverable",9));
            admin.update("insert into dataset(id,name,kind,sha256,body,created_by,space) values(?,'d','PARCEL',repeat('d',64),'{}',?,?)",
                dataset,"p6c_dispute",space);
            admin.update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date) values(?,?,'COMPLETED','test',current_date)",run,dataset);
            admin.update("insert into shipment_result(run_id,tracking_id,currency,status,recoverable,body) values(?,'CN901','CNY','ANOMALY_DETECTED',9,?::jsonb)",run,evidence);

            var mapper=TestMappers.p6c(s.jdbc.getDataSource()).disputeLegacy();
            assertEquals("COMPLETED",mapper.disputeLegacyRunStatus(run).getFirst());
            assertTrue(mapper.disputeLegacyRunStatus(UUID.randomUUID()).isEmpty());
            UUID caseId=UUID.randomUUID();
            mapper.disputeLegacyInsertCase(caseId,run,"CN901");
            UUID second=UUID.randomUUID();
            mapper.disputeLegacyInsertCase(second,run,"CN901");
            assertEquals(1,admin.queryForObject("select count(*) from dispute_case where run_id=? and tracking_id='CN901'",Integer.class,run));
            UUID actual=mapper.disputeLegacyCaseByRunTracking(run,"CN901").getFirst().get("id") instanceof UUID id?id:null;
            assertNotNull(actual);
            assertEquals(1,mapper.disputeLegacyInsertClaim(space,evidence,actual),"首次登记写入登记事实");
            assertEquals(0,mapper.disputeLegacyInsertClaim(space,evidence,UUID.randomUUID()),"相同凭证不得重复登记");
            assertEquals(Json.parse(evidence),Json.parse(mapper.disputeLegacyResultBody(run,"CN901").getFirst()));
            assertEquals(1,mapper.disputeLegacyMarkSent("alice",actual));
            assertEquals("DISPUTE_SENT",mapper.disputeLegacyCaseById(actual).getFirst().get("status"));
        }
    }
}
