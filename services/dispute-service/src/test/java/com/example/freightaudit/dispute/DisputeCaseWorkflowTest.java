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

/** 05-02/03/04：关系案件全状态机、角色与禁止自审、并发建案唯一、幂等重试与取消释放。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class DisputeCaseWorkflowTest extends DisputeTestSupport {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){datasource(registry);}

    @BeforeEach void clear(){reset();}

    @Test void fullLifecycleKeepsAmountsAndAllocationsConsistent() throws Exception{
        String space=space("flow"),actor="alice";
        var source=source(space,"DUPLICATE","25.00","CNY");
        var created=create(space,actor,source,null,null);
        assertThat(created.status()).isEqualTo(200);
        assertThat(created.json().path("binding").asText()).isEqualTo("BOUND");
        String id=created.json().path("id").asText();
        assertThat(GUARDS.values()).anyMatch(guard->"BOUND".equals(guard.state)&&id.equals(guard.boundCaseId));

        var detail=detail(space,actor,id);
        assertThat(detail.path("status").asText()).isEqualTo("DRAFT");
        assertThat(detail.path("claim").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(detail.path("allocations").get(0).path("amount").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(detail.path("actions").path("submit").asBoolean()).isTrue();

        assertThat(action(space,actor,"LOGISTICS",id,"submit",Map.of("version",0)).status()).isEqualTo(200);
        assertThat(detail(space,actor,id).path("status").asText()).isEqualTo("PENDING_REVIEW");

        // 退回→重送→批准：每次都由另一人复核。
        assertThat(action(space,"bob","REVIEWER",id,"return",Map.of("version",1,"reason","补凭证")).status())
            .isEqualTo(200);
        assertThat(action(space,actor,"LOGISTICS",id,"submit",Map.of("version",2)).status()).isEqualTo(200);
        assertThat(action(space,"bob","REVIEWER",id,"approve",Map.of("version",3)).status()).isEqualTo(200);
        assertThat(action(space,"bob","REVIEWER",id,"register",Map.of("version",4,"reference","REG-1")).status())
            .isEqualTo(200);
        assertThat(action(space,"bob","REVIEWER",id,"decision",
            Map.of("reference","CAR-1","accepted","25.00","note","全额认可")).status()).isEqualTo(200);
        assertThat(action(space,"carol","CASHIER",id,"payments",
            Map.of("reference","BANK-1","amount","25.00","note","到账")).status()).isEqualTo(200);
        assertThat(action(space,"bob","REVIEWER",id,"close",Map.of("version",6,"reason","已核销")).status())
            .isEqualTo(200);

        var closed=detail(space,actor,id);
        assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
        assertThat(closed.path("paid").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(closed.path("remaining").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(closed.path("entries")).hasSize(1);
    }

    @Test void selfReviewAndRoleLimitsStayClosed() throws Exception{
        String space=space("self");
        var source=source(space,"DUPLICATE","18.00","CNY");
        String id=create(space,"alice",source,null,null).json().path("id").asText();
        action(space,"alice","LOGISTICS",id,"submit",Map.of("version",0));
        // 同一人即使具备 REVIEWER 角色也不能批准自己经办的材料。
        var selfApprove=action(space,"alice","REVIEWER",id,"approve",Map.of("version",1));
        assertThat(selfApprove.status()).isEqualTo(400);
        assertThat(selfApprove.json().path("message").asText()).contains("另一人复核");
        // 无权限角色 → 403（identity 放行，业务角色拒绝）。
        assertThat(action(space,"dave","VIEWER",id,"approve",Map.of("version",1)).status()).isEqualTo(403);
        // identity 明确拒绝 → 403。
        assertThat(action(space,"denied-user","REVIEWER",id,"approve",Map.of("version",1)).status()).isEqualTo(403);
        // 版本冲突 → 409。
        assertThat(action(space,"bob","REVIEWER",id,"approve",Map.of("version",0)).status()).isEqualTo(409);
    }

    @Test void repeatedCreateWithSameAttemptReturnsSameCase() throws Exception{
        String space=space("idem");
        var source=source(space,"DUPLICATE","30.00","CNY");
        var body=createBody(source,null);
        var first=post("/internal/dispute/cases",body,"alice",space,"LOGISTICS","DISPUTE_CASE_CREATE");
        var second=post("/internal/dispute/cases",body,"alice",space,"LOGISTICS","DISPUTE_CASE_CREATE");
        assertThat(first.status()).isEqualTo(200);
        assertThat(second.status()).isEqualTo(200);
        assertThat(second.json().path("id").asText()).isEqualTo(first.json().path("id").asText());
        assertThat(second.json().path("existing").asBoolean()).isTrue();
    }

    @Test void concurrentCreateForOneObligationHasSingleWinner() throws Exception{
        String space=space("race");
        var source=source(space,"DUPLICATE","40.00","CNY");
        var pool=Executors.newFixedThreadPool(2);
        try{
            List<Callable<Response>> tasks=new ArrayList<>();
            tasks.add(()->post("/internal/dispute/cases",createBody(source,"attempt-a"),"alice",space,
                "LOGISTICS","DISPUTE_CASE_CREATE"));
            tasks.add(()->post("/internal/dispute/cases",createBody(source,"attempt-b"),"alice",space,
                "LOGISTICS","DISPUTE_CASE_CREATE"));
            var results=pool.invokeAll(tasks,30,TimeUnit.SECONDS);
            List<Integer> statuses=new ArrayList<>();
            for(var result:results)statuses.add(result.get().status());
            assertThat(statuses.stream().filter(status->status==200).count()).isEqualTo(1);
            assertThat(statuses.stream().filter(status->status==409).count()).isEqualTo(1);
            assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from dispute_case where space=?",
                Integer.class,space))).isEqualTo(1);
            assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from case_allocation where space=?",
                Integer.class,space))).isEqualTo(1);
        }finally{
            pool.shutdownNow();
        }
    }

    @Test void cancelReleasesAllocationAndAdmission() throws Exception{
        String space=space("cancel");
        var source=source(space,"DUPLICATE","22.00","CNY");
        String id=create(space,"alice",source,null,null).json().path("id").asText();
        assertThat(action(space,"alice","LOGISTICS",id,"cancel",Map.of("version",0,"reason","客户撤回")).status())
            .isEqualTo(200);
        var detail=detail(space,"alice",id);
        assertThat(detail.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(detail.path("allocations").get(0).path("state").asText()).isEqualTo("RELEASED");
        assertThat(GUARDS.values()).anyMatch(guard->"RELEASED".equals(guard.state));
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from claim_binding where case_id=?::uuid",
            String.class,id))).isEqualTo("RELEASED");
    }

    @Test void eligiblePageAnnotatesLocalAllocation() throws Exception{
        String space=space("eligible");
        var source=source(space,"DUPLICATE","25.00","CNY");
        java.util.UUID input=java.util.UUID.randomUUID();
        var row=new LinkedHashMap<String,Object>();
        row.put("assessmentId",source.assessment().toString());
        row.put("runId",source.run().toString());
        row.put("chargeLineId",source.line().toString());
        row.put("chargeRevisionId",source.revision().toString());
        row.put("difference","25.00");
        row.put("currency","CNY");
        row.put("obligationKey","DUPLICATE");
        row.put("feeCode","BASE");
        row.put("originalAmount","120.00");
        row.put("originalTracking","CN-1");
        row.put("shipmentId",java.util.UUID.randomUUID().toString());
        row.put("trackingNormalized","CN-1");
        row.put("externalLineId","L-1");
        row.put("statementNumber","ST-1");
        eligible(space,input,List.of(row));

        var before=post("/internal/dispute/cases/eligible",
            Json.write(Map.of("inputRevisionId",input.toString(),"offset",0,"limit",200)),
            "alice",space,"LOGISTICS","DISPUTE_CASE_ELIGIBLE");
        assertThat(before.status()).as(before.text()).isEqualTo(200);
        assertThat(before.json().get(0).path("available").decimalValue()).isEqualByComparingTo("25.00");

        create(space,"alice",source,"10.00",null);
        var after=post("/internal/dispute/cases/eligible",
            Json.write(Map.of("inputRevisionId",input.toString(),"offset",0,"limit",200)),
            "alice",space,"LOGISTICS","DISPUTE_CASE_ELIGIBLE");
        JsonNode item=after.json().get(0);
        assertThat(item.path("used").decimalValue()).isEqualByComparingTo("10.00");
        assertThat(item.path("available").decimalValue()).isEqualByComparingTo("15.00");
        assertThat(item.path("difference_id").asText()).isNotBlank();
    }

    /* ---------- helpers ---------- */

    String createBody(Source source,String attemptKey){
        var body=new LinkedHashMap<String,Object>();
        body.put("assessmentId",source.assessment().toString());
        body.put("title","CN-1 BASE 差额");
        body.put("reason","账单高于合同应收");
        if(attemptKey!=null)body.put("attemptKey",attemptKey);
        return Json.write(body);
    }
    Response create(String space,String actor,Source source,String amount,String attemptKey) throws Exception{
        String body=createBody(source,attemptKey);
        if(amount!=null)body=body.replaceFirst("\\{","{\"amount\":"+amount+",");
        return post("/internal/dispute/cases",body,actor,space,"LOGISTICS","DISPUTE_CASE_CREATE");
    }
    JsonNode detail(String space,String actor,String id) throws Exception{
        var response=get("/internal/dispute/cases/"+id,actor,space,"LOGISTICS","DISPUTE_CASE_VIEW");
        assertThat(response.status()).isEqualTo(200);
        return response.json();
    }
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
            case "close"->"/close";
            default->throw new IllegalArgumentException("未知动作 "+action);
        };
        String envelopeAction="payments".equals(action)?"DISPUTE_CASE_PAYMENT":"DISPUTE_CASE_"+action.toUpperCase();
        return post("/internal/dispute/cases/"+id+suffix,Json.write(body),actor,space,role,envelopeAction);
    }
}
