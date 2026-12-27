package com.example.freightaudit.dispute;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 05-05/06：LEGACY 建案/函件/登记与兼容核销；金额冻结（C1）、指纹来自 audit（C2）、整批原子。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class DisputeLegacyRecoveryTest extends DisputeTestSupport {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){datasource(registry);}

    @BeforeEach void clear(){reset();}

    @Test void legacyOpenIsIdempotentAndFreezesRequestedAmount() throws Exception{
        String space=space("legacy");
        UUID run=UUID.randomUUID();
        result(space,run,"UPS-1","80.00","CNY",none());
        var first=open(space,run,"UPS-1");
        assertThat(first.status()).isEqualTo(200);
        String id=first.json().path("id").asText();
        assertThat(first.json().path("requested_amount").decimalValue()).isEqualByComparingTo("80.00");

        // 结果变化后旧案金额不再跟随（A 报告 C1）。
        result(space,run,"UPS-1","999.00","CNY",none());
        var again=open(space,run,"UPS-1");
        assertThat(again.json().path("id").asText()).isEqualTo(id);
        assertThat(again.json().path("requested_amount").decimalValue()).isEqualByComparingTo("80.00");
        assertThat(again.json().path("requested_currency").asText()).isEqualTo("CNY");

        UUID badRun=UUID.randomUUID();
        result(space,badRun,"UPS-2","10.00","CNY",List.of("缺少交运记录"));
        var rejected=open(space,badRun,"UPS-2");
        assertThat(rejected.status()).isEqualTo(400);
        assertThat(rejected.json().path("message").asText()).contains("数据质量");
    }

    @Test void legacySubmitUsesAuditFingerprintAndRecoveryKeepsBalances() throws Exception{
        String space=space("recovery");
        UUID run=UUID.randomUUID();
        result(space,run,"UPS-9","80.00","CNY",none());
        String id=open(space,run,"UPS-9").json().path("id").asText();

        assertThat(edit(space,id,0,"请核查运单 UPS-9 的费用，争议金额为 CNY 80.00。").status()).isEqualTo(200);
        assertThat(submit(space,"bob","REVIEWER",id,1).status()).isEqualTo(200);
        var sent=get("/internal/dispute/legacy/"+id,"alice",space,"LOGISTICS","DISPUTE_LEGACY_VIEW");
        assertThat(sent.status()).isEqualTo(200);
        assertThat(sent.json().path("status").asText()).isEqualTo("DISPUTE_SENT");
        // 幂等：再次提交不报错也不重复登记。
        assertThat(submit(space,"bob","REVIEWER",id,2).status()).isEqualTo(200);
        String fingerprint=RESULTS.get(run+"|UPS-9").path("claimFingerprint").asText();
        assertThat(asTenant(space,()->jdbc.queryForObject("select fingerprint from claim_registration where case_id=?::uuid",
            String.class,id))).isEqualTo(fingerprint);

        var balances=get("/internal/dispute/recovery","alice",space,"REVIEWER","DISPUTE_RECOVERY_READ");
        assertThat(balances.status()).isEqualTo(200);
        assertThat(balances.json().path("cases")).hasSize(1);
        assertThat(balances.json().path("cases").get(0).path("requested").decimalValue()).isEqualByComparingTo("80.00");

        assertThat(recovery(space,id,"decision",Map.of("currency","CNY","reference","CAR-9","amount","50.00",
            "note","部分认可")).status()).isEqualTo(200);
        assertThat(recovery(space,id,"payment",Map.of("currency","CNY","reference","BANK-9","amount","20.00",
            "note","到账")).status()).isEqualTo(200);
        var duplicate=recovery(space,id,"payment",Map.of("currency","CNY","reference","BANK-9","amount","20.00",
            "note","到账"));
        assertThat(duplicate.status()).isEqualTo(200);
        assertThat(duplicate.json().path("duplicate").asBoolean()).isTrue();

        String entry=asTenant(space,()->jdbc.queryForObject("""
            select id::text from refund_entry where space=? and reference='BANK-9'
            """,String.class,space));
        assertThat(recovery(space,id,"payment",Map.of("currency","CNY","reference","REV-9","amount","20.00",
            "note","冲正","reverse",entry)).status()).isEqualTo(200);
        assertThat(asTenant(space,()->jdbc.queryForObject("select coalesce(sum(amount),0) from refund_entry where space=?",
            java.math.BigDecimal.class,space))).isEqualByComparingTo("0.00");

        var imported=post("/internal/dispute/recovery/"+id+"/import","{\"rows\":["+
            "{\"currency\":\"CNY\",\"reference\":\"BANK-10\",\"amount\":\"5.00\",\"note\":\"到账\"},"+
            "{\"currency\":\"CNY\",\"reference\":\"BANK-11\",\"amount\":\"5.00\",\"note\":\"到账\"}]}",
            "carol",space,"CASHIER","DISPUTE_RECOVERY_IMPORT");
        assertThat(imported.status()).isEqualTo(200);
        assertThat(imported.json().path("accepted").asInt()).isEqualTo(2);

        var rejected=post("/internal/dispute/recovery/"+id+"/import","{\"rows\":["+
            "{\"currency\":\"CNY\",\"reference\":\"BANK-12\",\"amount\":\"5.00\",\"note\":\"到账\"},"+
            "{\"currency\":\"CN\",\"reference\":\"BANK-13\",\"amount\":\"5.00\",\"note\":\"到账\"}]}",
            "carol",space,"CASHIER","DISPUTE_RECOVERY_IMPORT");
        assertThat(rejected.status()).isEqualTo(400);
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from refund_entry where space=? and reference in ('BANK-12','BANK-13')",
            Integer.class,space))).isZero();

        // 到账超过认可余额 → 拒绝，不产生流水。
        var over=recovery(space,id,"payment",Map.of("currency","CNY","reference","BANK-14","amount","100.00",
            "note","超额"));
        assertThat(over.status()).isEqualTo(400);
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from refund_entry where space=? and reference='BANK-14'",
            Integer.class,space))).isZero();
    }

    @Test void legacySubmitRejectsSelfReviewInOrganization() throws Exception{
        String space=space("legacy-self");
        UUID run=UUID.randomUUID();
        result(space,run,"UPS-7","15.00","CNY",none());
        String id=open(space,run,"UPS-7").json().path("id").asText();
        edit(space,id,0,"草稿内容");
        // draft_by=alice，alice 即使有 REVIEWER 也不能提交（企业案件须另一人）。
        var self=submit(space,"alice","REVIEWER",id,1);
        assertThat(self.status()).isEqualTo(400);
        assertThat(self.json().path("message").asText()).contains("另一人审核");
    }

    /* ---------- helpers ---------- */

    Response open(String space,UUID run,String tracking) throws Exception{
        var body=new LinkedHashMap<String,Object>();
        body.put("runId",run.toString());body.put("tracking",tracking);
        return post("/internal/dispute/legacy/open",Json.write(body),"alice",space,"LOGISTICS","DISPUTE_LEGACY_OPEN");
    }
    Response edit(String space,String id,long version,String draft) throws Exception{
        return post("/internal/dispute/legacy/"+id+"/edit",Json.write(Map.of("version",version,"draft",draft)),
            "alice",space,"LOGISTICS","DISPUTE_LEGACY_EDIT");
    }
    Response submit(String space,String actor,String role,String id,long version) throws Exception{
        return post("/internal/dispute/legacy/"+id+"/submit",Json.write(Map.of("version",version)),
            actor,space,role,"DISPUTE_LEGACY_SUBMIT");
    }
    Response recovery(String space,String id,String action,Map<String,Object> body) throws Exception{
        String path=switch(action){
            case "decision"->"/decision";
            case "payment"->"/payment";
            case "return"->"/return";
            default->throw new IllegalArgumentException("未知核销动作 "+action);
        };
        String envelopeAction=switch(action){
            case "decision"->"DISPUTE_RECOVERY_DECISION";
            case "payment"->"DISPUTE_RECOVERY_PAYMENT";
            default->"DISPUTE_RECOVERY_RETURN";
        };
        String role="decision".equals(action)?"REVIEWER":"CASHIER";
        return post("/internal/dispute/recovery/"+id+path,Json.write(body),"carol",space,role,envelopeAction);
    }
}
