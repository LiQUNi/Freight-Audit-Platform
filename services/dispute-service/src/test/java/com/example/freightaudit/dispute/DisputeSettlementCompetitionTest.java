package com.example.freightaudit.dispute;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 05-06：回执/到账/冲正/结案守恒。并发到账不超额、冲正至多一次、结案要求净到账=认可、
 * 结案后冲正按原规则重开并留审计事件。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class DisputeSettlementCompetitionTest extends DisputeTestSupport {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){datasource(registry);}

    @BeforeEach void clear(){reset();}

    @Test void concurrentPaymentsCannotExceedAcceptedAmount() throws Exception{
        String space=space("pay-race");
        var source=source(space,"DUPLICATE","60.00","CNY");
        String id=create(space,"alice",source,null,null).json().path("id").asText();
        action(space,"alice","LOGISTICS",id,"submit",Map.of("version",0));
        action(space,"bob","REVIEWER",id,"approve",Map.of("version",1));
        action(space,"bob","REVIEWER",id,"register",Map.of("version",2,"reference","REG-P1"));
        action(space,"bob","REVIEWER",id,"decision",
            Map.of("reference","CAR-P1","accepted","60.00","note","全额认可"));

        var pool=Executors.newFixedThreadPool(2);
        try{
            List<Callable<Response>> tasks=new ArrayList<>();
            tasks.add(()->action(space,"carol","CASHIER",id,"payments",
                Map.of("reference","BANK-P1","amount","60.00","note","到账")));
            tasks.add(()->action(space,"carol","CASHIER",id,"payments",
                Map.of("reference","BANK-P2","amount","60.00","note","到账")));
            var results=pool.invokeAll(tasks,60,TimeUnit.SECONDS);
            List<Integer> statuses=new ArrayList<>();
            for(var result:results)statuses.add(result.get().status());
            assertThat(statuses.stream().filter(status->status==200).count()).as(statuses.toString()).isEqualTo(1);
            assertThat(statuses.stream().filter(status->status==400).count()).isEqualTo(1);
        }finally{
            pool.shutdownNow();
        }
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select coalesce(sum(amount),0) from refund_entry where space=?",java.math.BigDecimal.class,space)))
            .isEqualByComparingTo("60.00");
        JsonNode detail=detail(space,"alice",id);
        assertThat(detail.path("remaining").decimalValue()).isEqualByComparingTo("0.00");
    }

    @Test void reversalHappensAtMostOnce() throws Exception{
        String space=space("rev-race");
        var source=source(space,"DUPLICATE","40.00","CNY");
        String id=create(space,"alice",source,null,null).json().path("id").asText();
        action(space,"alice","LOGISTICS",id,"submit",Map.of("version",0));
        action(space,"bob","REVIEWER",id,"approve",Map.of("version",1));
        action(space,"bob","REVIEWER",id,"register",Map.of("version",2,"reference","REG-R1"));
        action(space,"bob","REVIEWER",id,"decision",
            Map.of("reference","CAR-R1","accepted","40.00","note","全额认可"));
        action(space,"carol","CASHIER",id,"payments",Map.of("reference","BANK-R1","amount","40.00","note","到账"));
        String entry=asTenant(space,()->jdbc.queryForObject(
            "select id::text from refund_entry where space=? and reference='BANK-R1'",String.class,space));

        var pool=Executors.newFixedThreadPool(2);
        try{
            List<Callable<Response>> tasks=new ArrayList<>();
            tasks.add(()->action(space,"carol","CASHIER",id,"reversals",
                Map.of("entry",entry,"reference","REV-A","amount","40.00","note","冲正")));
            tasks.add(()->action(space,"carol","CASHIER",id,"reversals",
                Map.of("entry",entry,"reference","REV-B","amount","40.00","note","冲正")));
            var results=pool.invokeAll(tasks,60,TimeUnit.SECONDS);
            List<Integer> statuses=new ArrayList<>();
            for(var result:results)statuses.add(result.get().status());
            assertThat(statuses.stream().filter(status->status==200).count()).as(statuses.toString()).isEqualTo(1);
            assertThat(asTenant(space,()->jdbc.queryForObject(
                "select count(*) from refund_entry where space=? and reversal_of=?::uuid",Integer.class,space,entry)))
                .isEqualTo(1);
        }finally{
            pool.shutdownNow();
        }
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select coalesce(sum(amount),0) from refund_entry where space=?",java.math.BigDecimal.class,space)))
            .isEqualByComparingTo("0.00");
        // 再次冲正同一流水被拒（唯一约束 + 预检查）。
        var again=action(space,"carol","CASHIER",id,"reversals",
            Map.of("entry",entry,"reference","REV-C","amount","40.00","note","冲正"));
        assertThat(again.status()).isEqualTo(409);
    }

    @Test void closeRequiresPaidEqualsAcceptedAndReversalReopens() throws Exception{
        String space=space("close");
        var source=source(space,"DUPLICATE","25.00","CNY");
        String id=create(space,"alice",source,null,null).json().path("id").asText();
        action(space,"alice","LOGISTICS",id,"submit",Map.of("version",0));
        action(space,"bob","REVIEWER",id,"approve",Map.of("version",1));
        action(space,"bob","REVIEWER",id,"register",Map.of("version",2,"reference","REG-C1"));
        action(space,"bob","REVIEWER",id,"decision",
            Map.of("reference","CAR-C1","accepted","25.00","note","全额认可"));
        action(space,"carol","CASHIER",id,"payments",Map.of("reference","BANK-C1","amount","10.00","note","部分到账"));

        long version=detail(space,"alice",id).path("version").asLong();
        var premature=action(space,"bob","REVIEWER",id,"close",Map.of("version",version,"reason","提前结案"));
        assertThat(premature.status()).isEqualTo(400);
        assertThat(premature.json().path("message").asText()).contains("净到账与认可金额不一致");

        action(space,"carol","CASHIER",id,"payments",Map.of("reference","BANK-C2","amount","15.00","note","补齐"));
        version=detail(space,"alice",id).path("version").asLong();
        assertThat(action(space,"bob","REVIEWER",id,"close",Map.of("version",version,"reason","已核销")).status())
            .isEqualTo(200);
        assertThat(detail(space,"alice",id).path("status").asText()).isEqualTo("CLOSED");

        // 结案后冲正：按原规则重开，保留原回执与流水，记 CASE_REOPENED 审计。
        String entry=asTenant(space,()->jdbc.queryForObject(
            "select id::text from refund_entry where space=? and reference='BANK-C2'",String.class,space));
        var reversed=action(space,"carol","CASHIER",id,"reversals",
            Map.of("entry",entry,"reference","REV-C2","amount","15.00","note","客户拒付"));
        assertThat(reversed.status()).as(reversed.text()).isEqualTo(200);
        assertThat(reversed.json().path("reopened").asBoolean()).isTrue();

        JsonNode reopened=detail(space,"alice",id);
        assertThat(reopened.path("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(reopened.path("paid").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(reopened.path("accepted").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(reopened.path("reopen_reason").asText()).isEqualTo("客户拒付");
        assertThat(asTenant(space,()->jdbc.queryForObject("""
            select count(*) from dispute_event where space=? and action='CASE_REOPENED' and resource_id=?
            """,Integer.class,space,id))).isEqualTo(1);

        // 重开后补齐余额可再次结案，金额守恒。
        assertThat(action(space,"carol","CASHIER",id,"payments",
            Map.of("reference","BANK-C3","amount","15.00","note","重新到账")).status()).isEqualTo(200);
        long closeVersion=detail(space,"alice",id).path("version").asLong();
        assertThat(action(space,"bob","REVIEWER",id,"close",
            Map.of("version",closeVersion,"reason","再次核销")).status()).isEqualTo(200);
        JsonNode closed=detail(space,"alice",id);
        assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
        assertThat(closed.path("paid").decimalValue()).isEqualByComparingTo("25.00");
    }

    @Test void duplicateDecisionKeepsSingleReceipt() throws Exception{
        String space=space("decision-idem");
        var source=source(space,"DUPLICATE","12.00","CNY");
        String id=create(space,"alice",source,null,null).json().path("id").asText();
        action(space,"alice","LOGISTICS",id,"submit",Map.of("version",0));
        action(space,"bob","REVIEWER",id,"approve",Map.of("version",1));
        action(space,"bob","REVIEWER",id,"register",Map.of("version",2,"reference","REG-D1"));
        Map<String,Object> body=Map.of("reference","CAR-D1","accepted","12.00","note","认可");
        assertThat(action(space,"bob","REVIEWER",id,"decision",body).status()).isEqualTo(200);
        assertThat(action(space,"bob","REVIEWER",id,"decision",body).status()).isEqualTo(200);
        var conflicting=action(space,"bob","REVIEWER",id,"decision",
            Map.of("reference","CAR-D2","accepted","11.00","note","改口"));
        assertThat(conflicting.status()).isEqualTo(409);
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select count(*) from carrier_decision where space=?",Integer.class,space))).isEqualTo(1);
    }

    /* ---------- helpers ---------- */

    Response action(String space,String actor,String role,String id,String action,Map<String,Object> body)
            throws Exception{
        String suffix=switch(action){
            case "submit"->"/submit";
            case "return"->"/return";
            case "approve"->"/approve";
            case "register"->"/register";
            case "cancel"->"/cancel";
            case "decision"->"/decision";
            case "payments"->"/payments";
            case "reversals"->"/reversals";
            case "close"->"/close";
            default->throw new IllegalArgumentException("未知动作 "+action);
        };
        String envelopeAction=switch(action){
            case "payments"->"DISPUTE_CASE_PAYMENT";
            case "reversals"->"DISPUTE_CASE_REVERSE";
            default->"DISPUTE_CASE_"+action.toUpperCase();
        };
        return post("/internal/dispute/cases/"+id+suffix,Json.write(body),actor,space,role,envelopeAction);
    }
    Response create(String space,String actor,Source source,String amount,String attemptKey) throws Exception{
        var body=new LinkedHashMap<String,Object>();
        body.put("assessmentId",source.assessment().toString());
        body.put("title","CN-1 BASE 差额");
        body.put("reason","账单高于合同应收");
        if(attemptKey!=null)body.put("attemptKey",attemptKey);
        if(amount!=null)body.put("amount",amount);
        return post("/internal/dispute/cases",Json.write(body),actor,space,"LOGISTICS","DISPUTE_CASE_CREATE");
    }
    JsonNode detail(String space,String actor,String id) throws Exception{
        var response=get("/internal/dispute/cases/"+id,actor,space,"LOGISTICS","DISPUTE_CASE_VIEW");
        assertThat(response.status()).as(response.text()).isEqualTo(200);
        return response.json();
    }
}
