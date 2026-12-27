package com.example.freightaudit.dispute;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 05-02/03/04：同一收费义务被其他 run/许可占用时不得建第二个案件；来源版本过期（旧协调者）拒绝且零写入；
 * 重复/乱序核销请求收敛，不产生事实。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class DisputeAdmissionCompetitionTest extends DisputeTestSupport {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){datasource(registry);}

    @BeforeEach void clear(){reset();}

    @Test void obligationHeldByAnotherRunBlocksSecondCase() throws Exception{
        String space=space("held");
        var source=source(space,"DUPLICATE","33.00","CNY");
        // 另一个 run 的许可已占用同一收费义务（audit 的 guard 以 space|line|obligation 为键）。
        String key=space+"|"+source.line()+"|"+source.obligation();
        var held=new Guard();
        held.claimKey="other-run-claim";held.state="ACTIVE";held.sourceVersion=3;
        GUARDS.put(key,held);

        var blocked=create(space,"alice",source,null);
        assertThat(blocked.status()).as(blocked.text()).isEqualTo(409);
        assertThat(blocked.json().path("message").asText()).contains("生效中的索赔准入");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from dispute_case where space=?",
            Integer.class,space))).isZero();
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from confirmed_difference where space=?",
            Integer.class,space))).isZero();
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from case_allocation where space=?",
            Integer.class,space))).isZero();

        // 许可释放后同一收费义务可再建案，额度不被放大。
        held.state="RELEASED";held.boundCaseId=null;
        var allowed=create(space,"alice",source,null);
        assertThat(allowed.status()).as(allowed.text()).isEqualTo(200);
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select coalesce(sum(confirmed_amount),0) from confirmed_difference where space=?",
            java.math.BigDecimal.class,space))).isEqualByComparingTo("33.00");
    }

    @Test void staleSourceVersionIsRejectedWithoutWrites() throws Exception{
        String space=space("stale");
        var source=source(space,"DUPLICATE","19.00","CNY",2);
        String key=space+"|"+source.line()+"|"+source.obligation();
        var guard=new Guard();
        guard.claimKey="newer-claim";guard.state="RELEASED";guard.sourceVersion=5;
        GUARDS.put(key,guard);

        var rejected=create(space,"alice",source,null);
        assertThat(rejected.status()).as(rejected.text()).isEqualTo(409);
        assertThat(rejected.json().path("message").asText()).contains("来源版本已变化");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from dispute_case where space=?",
            Integer.class,space))).isZero();
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from claim_binding where space=?",
            Integer.class,space))).isZero();
    }

    @Test void outOfOrderSettlementRequestsLeaveNoFacts() throws Exception{
        String space=space("order");
        UUID run=UUID.randomUUID();
        result(space,run,"UPS-O1","50.00","CNY",none());
        String id=post("/internal/dispute/legacy/open",
            Json.write(Map.of("runId",run.toString(),"tracking","UPS-O1")),
            "alice",space,"LOGISTICS","DISPUTE_LEGACY_OPEN").json().path("id").asText();
        post("/internal/dispute/legacy/"+id+"/edit",Json.write(Map.of("version",0,"draft","请核查 UPS-O1")),
            "alice",space,"LOGISTICS","DISPUTE_LEGACY_EDIT");
        post("/internal/dispute/legacy/"+id+"/submit",Json.write(Map.of("version",1)),
            "bob",space,"REVIEWER","DISPUTE_LEGACY_SUBMIT");

        // 未回执先到账 → 拒绝。
        var early=post("/internal/dispute/recovery/"+id+"/payment",
            Json.write(Map.of("currency","CNY","reference","BANK-O1","amount","10.00","note","到账")),
            "carol",space,"CASHIER","DISPUTE_RECOVERY_PAYMENT");
        assertThat(early.status()).isEqualTo(400);

        // 回执后：冲正不存在的流水 → 404（不写入任何流水）。
        post("/internal/dispute/recovery/"+id+"/decision",
            Json.write(Map.of("currency","CNY","reference","CAR-O1","amount","10.00","note","认可")),
            "carol",space,"REVIEWER","DISPUTE_RECOVERY_DECISION");
        var unknown=post("/internal/dispute/recovery/"+id+"/payment",
            Json.write(Map.of("currency","CNY","reference","REV-O1","amount","10.00","note","冲正",
                "reverse",UUID.randomUUID().toString())),
            "carol",space,"CASHIER","DISPUTE_RECOVERY_PAYMENT");
        assertThat(unknown.status()).isEqualTo(404);
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select count(*) from refund_entry where space=? and reference='REV-O1'",Integer.class,space))).isZero();

        // 重复到账请求只记一笔（同一流水号重放）。
        for(int attempt=0;attempt<3;attempt++){
            var paid=post("/internal/dispute/recovery/"+id+"/payment",
                Json.write(Map.of("currency","CNY","reference","BANK-O2","amount","10.00","note","到账")),
                "carol",space,"CASHIER","DISPUTE_RECOVERY_PAYMENT");
            assertThat(paid.status()).isEqualTo(200);
        }
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select count(*) from refund_entry where space=? and reference='BANK-O2'",Integer.class,space)))
            .isEqualTo(1);
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select coalesce(sum(amount),0) from refund_entry where space=?",java.math.BigDecimal.class,space)))
            .isEqualByComparingTo("10.00");
    }

    /* ---------- helpers ---------- */

    Response create(String space,String actor,Source source,String attemptKey) throws Exception{
        var body=new LinkedHashMap<String,Object>();
        body.put("assessmentId",source.assessment().toString());
        body.put("title","CN-1 BASE 差额");
        body.put("reason","账单高于合同应收");
        if(attemptKey!=null)body.put("attemptKey",attemptKey);
        return post("/internal/dispute/cases",Json.write(body),actor,space,"LOGISTICS","DISPUTE_CASE_CREATE");
    }
}
