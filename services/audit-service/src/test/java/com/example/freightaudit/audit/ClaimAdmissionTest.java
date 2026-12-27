package com.example.freightaudit.audit;

import static org.junit.jupiter.api.Assertions.*;

import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.security.EnvelopeVerifier;
import com.example.freightaudit.audit.security.TenantContext;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * V3-04-B / 04-03：FIN 准入与源变更保护的真实双进程反例（HTTP + 真实 PostgreSQL）。
 * 覆盖重复/竞争/失联重试/过期/旧令牌/跨 run，全部以数据库净结果判定，不以接口 200 判定。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class ClaimAdmissionTest extends AuditTestSupport {
    static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("postgres:16-alpine").withDatabaseName("audit_v3_04_b_api");
    static{PG.start();}
    @DynamicPropertySource static void datasource(DynamicPropertyRegistry registry){
        AuditTestSupport.datasource(registry,PG);
    }

    @org.springframework.beans.factory.annotation.Autowired ParcelRelationRepository relations;

    @Test void pendingAdjustmentPersistsTheConfirmedActor(){
        String space=space("adj");Source source=seed(space);
        var tenant=new TenantContext("alice",space,"LOGISTICS");
        relations.pendingAdjustment(tenant,source.revision(),null,"ORIGINAL","CNY","STMT-E04","L2","待关联原始收费行");
        Map<String,Object> row=jdbc.queryForMap(
            "select created_by,state,kind from charge_adjustment where space=? and source_revision_id=?",space,source.revision());
        assertEquals("alice",row.get("created_by"),"确认账单产生的调整必须记录操作者");
        assertEquals("PENDING",row.get("state"));
        assertEquals("ORIGINAL",row.get("kind"));
    }

    @Test void batchPendingAdjustmentsPersistsTheConfirmedActor(){
        String space=space("adjb");Source source=seed(space);
        var tenant=new TenantContext("alice",space,"LOGISTICS");
        relations.batchPendingAdjustments(tenant,List.<Object[]>of(new Object[]{UUID.randomUUID(),space,source.revision(),
            "ORIGINAL",null,"CNY","待关联原始收费行","STMT-E04","L3"}));
        Map<String,Object> row=jdbc.queryForMap(
            "select created_by,kind,reference_line from charge_adjustment where space=? and source_revision_id=?",space,source.revision());
        assertEquals("alice",row.get("created_by"));
        assertEquals("ORIGINAL",row.get("kind"));
        assertEquals("L3",row.get("reference_line"));
    }

    @Test void acquireIsPersistedAndIdempotentPerClaimKey() throws Exception {
        String space=space("acq");Source source=seed(space);String key=claimKey(space,source.line(),"EXPECTED");
        var first=acquire(space,"alice",acquireBody(space,source,"EXPECTED"));
        assertEquals(200,first.status(),first.text());
        assertEquals("ALLOW",first.json().path("decision").asText());
        assertEquals("ACTIVE",first.json().path("state").asText());
        assertEquals(1,first.json().path("sourceVersion").asLong());
        String token=first.json().path("guardToken").asText();
        assertTrue(token.startsWith("g:"));

        var again=acquire(space,"alice",acquireBody(space,source,"EXPECTED"));
        assertEquals(200,again.status(),again.text());
        assertEquals(token,again.json().path("guardToken").asText(),"同 claimKey 重试必须返回同一许可");

        assertEquals(1,jdbc.queryForObject("select count(*) from source_claim_guard where space=?",Integer.class,space));
        assertEquals("ACTIVE",jdbc.queryForObject("select state from source_claim_guard where space=? and claim_key=?",
            String.class,space,key));
        assertEquals(2,jdbc.queryForObject("select count(*) from audit_event where space=? and action in ('CLAIM_ACQUIRED','CLAIM_RETRIED')",
            Integer.class,space));
    }

    @Test void secondClaimKeyForSameObligationIsHeld() throws Exception {
        String space=space("held");Source source=seed(space);
        assertEquals(200,acquire(space,"alice",acquireBody(space,source,"EXPECTED")).status());
        String other="sha256:"+EnvelopeVerifier.sha256(("held-"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8));
        var second=acquire(space,"bob",acquireBody(other,source.line(),"EXPECTED",source.assessment(),
            source.run(),"CNY","25.00",null));
        assertEquals(409,second.status(),second.text());
        assertEquals("CLAIM_HELD",second.code());
        assertEquals(1,jdbc.queryForObject("select count(*) from source_claim_guard where space=? and charge_line_id=?",
            Integer.class,space,source.line()));
    }

    @Test void differentObligationsOnSameLineAreIndependent() throws Exception {
        String space=space("oblig");Source source=seed(space);
        assertEquals(200,acquire(space,"alice",acquireBody(space,source,"EXPECTED")).status());
        UUID duplicate=assessment(space,source,"25.00","CNY","ELIGIBLE");
        var body=acquireBody(claimKey(space,source.line(),"DUPLICATE"),source.line(),"DUPLICATE",duplicate,
            source.run(),"CNY","25.00",null);
        assertEquals(200,acquire(space,"alice",body).status());
        assertEquals(2,jdbc.queryForObject("select count(*) from source_claim_guard where space=?",Integer.class,space));
    }

    @Test void ineligibleCurrencyAndZeroDifferenceAreRejected() throws Exception {
        String space=space("inel");Source source=seed(space);
        UUID notEligible=assessment(space,source,"25.00","CNY","INELIGIBLE");
        var rejected=acquire(space,"alice",acquireBody(claimKey(space,source.line(),"X"),source.line(),"X",
            notEligible,source.run(),"CNY","25.00",null));
        assertEquals(409,rejected.status(),rejected.text());
        assertEquals("CLAIM_NOT_ELIGIBLE",rejected.code());

        var usd=acquire(space,"alice",acquireBody(claimKey(space,source.line(),"Y"),source.line(),"Y",
            source.assessment(),source.run(),"USD","25.00",null));
        assertEquals(409,usd.status(),usd.text());

        UUID zero=assessment(space,source,"0.00","CNY","NEEDS_REVIEW");
        var noAmount=acquire(space,"alice",acquireBody(claimKey(space,source.line(),"Z"),source.line(),"Z",
            zero,source.run(),"CNY","0.00",null));
        assertEquals(409,noAmount.status(),noAmount.text());
        assertEquals(0,jdbc.queryForObject("select count(*) from source_claim_guard where space=?",Integer.class,space));
    }

    @Test void staleExpectedVersionIsDiagnosable() throws Exception {
        String space=space("ver");Source source=seed(space);
        var created=adjust(space,"alice",source.line(),source.revision(),new BigDecimal("5.00"));
        assertEquals(200,created.status(),created.text());
        var resolved=resolveAdjustment(space,"alice",created.json().path("adjustmentId").asText(),"CONFIRMED");
        assertEquals(200,resolved.status(),resolved.text());
        var stale=acquire(space,"alice",acquireBody(claimKey(space,source.line(),"EXPECTED"),source.line(),
            "EXPECTED",source.assessment(),source.run(),"CNY","25.00",1L));
        assertEquals(409,stale.status(),stale.text());
        assertEquals("SOURCE_VERSION_CONFLICT",stale.code());
        assertEquals(3,stale.json().path("detail").path("sourceVersion").asLong());
    }

    @Test void sourceMutationIsBlockedWhileClaimIsActive() throws Exception {
        String space=space("block");Source source=seed(space);
        assertEquals(200,acquire(space,"alice",acquireBody(space,source,"EXPECTED")).status());
        var blocked=adjust(space,"alice",source.line(),source.revision(),new BigDecimal("5.00"));
        assertEquals(409,blocked.status(),blocked.text());
        assertEquals("SOURCE_CONFLICT",blocked.code());
        assertEquals(0,jdbc.queryForObject("select count(*) from charge_adjustment where space=?",Integer.class,space));
        assertEquals(1L,jdbc.queryForObject("select source_version from charge_line where space=? and id=?",
            Long.class,space,source.line()));
    }

    @Test void releaseAllowsMutationAndReacquireWithNewVersion() throws Exception {
        String space=space("rel");Source source=seed(space);
        String key=claimKey(space,source.line(),"EXPECTED");
        assertEquals(200,acquire(space,"alice",acquireBody(space,source,"EXPECTED")).status());
        assertEquals(200,release(space,"alice",key,"草稿取消").status(),"ACTIVE 许可可由调用方显式释放");
        var created=adjust(space,"alice",source.line(),source.revision(),new BigDecimal("5.00"));
        assertEquals(200,created.status(),created.text());
        var resolved=resolveAdjustment(space,"alice",created.json().path("adjustmentId").asText(),"CONFIRMED");
        assertEquals(200,resolved.status(),resolved.text());
        var reacquire=acquire(space,"alice",acquireBody(key,source.line(),"EXPECTED",source.assessment(),
            source.run(),"CNY","25.00",3L));
        assertEquals(200,reacquire.status(),reacquire.text());
        assertEquals("ACTIVE",reacquire.json().path("state").asText());
        assertEquals("ACTIVE",jdbc.queryForObject("select state from source_claim_guard where space=? and claim_key=?",
            String.class,space,key),"释放后重新取得资格复用同一义务行并回到 ACTIVE");
        assertEquals(1,jdbc.queryForObject("select count(*) from source_claim_guard where space=?",Integer.class,space));
        assertEquals(1,jdbc.queryForObject("select count(*) from audit_event where space=? and action='CLAIM_RELEASED'",
            Integer.class,space));
    }

    @Test void boundGuardBlocksMutationAndRequiresReasonToRelease() throws Exception {
        String space=space("bind");Source source=seed(space);
        String key=claimKey(space,source.line(),"EXPECTED");
        assertEquals(200,acquire(space,"alice",acquireBody(space,source,"EXPECTED")).status());
        UUID caseId=UUID.randomUUID();
        var bound=bind(space,"alice",key,caseId);
        assertEquals(200,bound.status(),bound.text());
        assertEquals("BOUND",bound.json().path("state").asText());
        assertEquals(200,bind(space,"alice",key,caseId).status(),"同案件重复绑定必须幂等");
        var other=bind(space,"alice",key,UUID.randomUUID());
        assertEquals(409,other.status(),other.text());
        assertEquals("CLAIM_HELD",other.code());

        assertEquals(409,adjust(space,"alice",source.line(),source.revision(),new BigDecimal("5.00")).status());
        assertEquals(400,release(space,"alice",key,"").status(),"释放已绑定许可必须填写取消原因");
        assertEquals(200,release(space,"alice",key,"案件取消").status());
        assertEquals(200,adjust(space,"alice",source.line(),source.revision(),new BigDecimal("5.00")).status());
    }

    @Test void expiredActiveGuardAllowsMutationAndOldTokenCannotBind() throws Exception {
        String space=space("exp");Source source=seed(space);
        String key=claimKey(space,source.line(),"EXPECTED");
        var acquired=acquire(space,"alice",acquireBody(space,source,"EXPECTED"));
        assertEquals(200,acquired.status());
        jdbc.update("update source_claim_guard set expires_at=now()-interval '1 minute' where space=? and claim_key=?",space,key);

        var adjustResponse=adjust(space,"alice",source.line(),source.revision(),new BigDecimal("5.00"));
        assertEquals(200,adjustResponse.status(),"过期 ACTIVE 不得继续阻止源变更："+adjustResponse.text());
        assertEquals(200,resolveAdjustment(space,"alice",adjustResponse.json().path("adjustmentId").asText(),"CONFIRMED").status());
        assertEquals("EXPIRED",jdbc.queryForObject("select state from source_claim_guard where space=? and claim_key=?",
            String.class,space,key));
        var staleBind=bind(space,"alice",key,UUID.randomUUID());
        assertEquals(409,staleBind.status(),staleBind.text());
        assertEquals("CLAIM_INACTIVE",staleBind.code());

        var renewed=acquire(space,"alice",acquireBody(key,source.line(),"EXPECTED",source.assessment(),
            source.run(),"CNY","25.00",3L));
        assertEquals(200,renewed.status(),renewed.text());
        assertNotEquals(acquired.json().path("guardToken").asText(),renewed.json().path("guardToken").asText(),
            "重新取得资格必须换发新令牌");
    }

    @Test void boundGuardIsNeverReleasedByExpiry() throws Exception {
        String space=space("bexp");Source source=seed(space);
        String key=claimKey(space,source.line(),"EXPECTED");
        assertEquals(200,acquire(space,"alice",acquireBody(space,source,"EXPECTED")).status());
        assertEquals(200,bind(space,"alice",key,UUID.randomUUID()).status());
        jdbc.update("update source_claim_guard set expires_at=now()-interval '1 day' where space=? and claim_key=?",space,key);
        assertEquals(409,adjust(space,"alice",source.line(),source.revision(),new BigDecimal("5.00")).status(),
            "已绑定占用不得因过期被释放");
        var queried=query(space,"alice",key);
        assertEquals(200,queried.status(),queried.text());
        assertEquals("BOUND",queried.json().path("state").asText());
    }

    @Test void queryReadsPersistedStateNotMemory() throws Exception {
        String space=space("persist");Source source=seed(space);
        String key=claimKey(space,source.line(),"EXPECTED");
        var acquired=acquire(space,"alice",acquireBody(space,source,"EXPECTED"));
        assertEquals(200,acquired.status());
        jdbc.update("update source_claim_guard set state='RELEASED',release_reason='外部恢复' where space=? and claim_key=?",space,key);
        var queried=query(space,"alice",key);
        assertEquals(200,queried.status(),queried.text());
        assertEquals("RELEASED",queried.json().path("state").asText(),"许可状态只以数据库为准");
        assertEquals(acquired.json().path("guardToken").asText(),queried.json().path("guardToken").asText());
    }

    @Test void digestAndSignatureMismatchAreRejected() throws Exception {
        String space=space("sig");Source source=seed(space);
        String body=acquireBody(space,source,"EXPECTED");
        var mismatched=postSigned("/internal/audit/claims/acquire",body,
            signedDigest("alice",space,"LOGISTICS","AUDIT_CLAIM_ACQUIRE","0".repeat(64),20));
        assertEquals(401,mismatched.status(),mismatched.text());
        assertEquals("UNAUTHENTICATED",mismatched.code());

        var unsigned=postSigned("/internal/audit/claims/acquire",body,new Signed("",""));
        assertEquals(401,unsigned.status(),unsigned.text());
        assertEquals(0,jdbc.queryForObject("select count(*) from source_claim_guard where space=?",Integer.class,space));
    }

    @Test void concurrentClaimsOnSameObligationHaveSingleWinner() throws Exception {
        String space=space("race");Source source=seed(space);
        int attempts=6;
        var keys=new ArrayList<String>();
        for(int index=0;index<attempts;index++)keys.add(claimKey(space,source.line(),"EXPECTED")+"-"+index);
        List<Integer> statuses=parallel(keys.stream().<Callable<Integer>>map(key->()->acquire(space,"racer-"+key.substring(key.length()-1),
            acquireBody(key,source.line(),"EXPECTED",source.assessment(),source.run(),"CNY","25.00",null)).status()).toList());
        assertEquals(1,statuses.stream().filter(status->status==200).count(),"同一义务并发只允许一个许可："+statuses);
        assertEquals(attempts-1,statuses.stream().filter(status->status==409).count(),"其余必须可诊断拒绝："+statuses);
        assertEquals(1,jdbc.queryForObject("select count(*) from source_claim_guard where space=? and state='ACTIVE'",
            Integer.class,space));
    }

    @Test void concurrentMutationAndClaimNeverBothSucceed() throws Exception {
        for(int round=0;round<10;round++){
            String space=space("mix");Source source=seed(space);
            String key=claimKey(space,source.line(),"EXPECTED");
            List<Integer> statuses=parallel(List.of(
                ()->adjust(space,"adjuster",source.line(),source.revision(),new BigDecimal("5.00")).status(),
                ()->acquire(space,"claimer",acquireBody(key,source.line(),"EXPECTED",source.assessment(),
                    source.run(),"CNY","25.00",1L)).status()));
            long succeeded=statuses.stream().filter(status->status==200).count();
            assertEquals(1,succeeded,"源变更与准入不得同时成功（第 "+round+" 轮）："+statuses);
            long version=jdbc.queryForObject("select source_version from charge_line where space=? and id=?",
                Long.class,space,source.line());
            boolean claimed=jdbc.queryForObject("select count(*) from source_claim_guard where space=? and state='ACTIVE'",
                Integer.class,space)==1;
            assertEquals(claimed?1L:2L,version,"许可成功时源版本不变，变更成功时版本 +1");
        }
    }

    private static List<Integer> parallel(List<Callable<Integer>> tasks) throws Exception {
        var pool=Executors.newFixedThreadPool(tasks.size());
        var latch=new CountDownLatch(1);
        try{
            List<Future<Integer>> futures=new ArrayList<>();
            for(var task:tasks)futures.add(pool.submit(()->{latch.await(10,TimeUnit.SECONDS);return task.call();}));
            latch.countDown();
            List<Integer> results=new ArrayList<>();
            for(var future:futures)results.add(future.get(60,TimeUnit.SECONDS));
            return results;
        }finally{
            pool.shutdownNow();
        }
    }
}
