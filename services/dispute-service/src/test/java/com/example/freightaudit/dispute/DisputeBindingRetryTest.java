package com.example.freightaudit.dispute;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.freightaudit.dispute.domain.BindingRetryWorker;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 05-04/07：audit 不可达不建案；绑定/释放失败留待重试，恢复后显式收敛，不把失败当成功。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class DisputeBindingRetryTest extends DisputeTestSupport {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){datasource(registry);}

    @Autowired BindingRetryWorker worker;

    @BeforeEach void clear(){reset();}

    @Test void bindFailureKeepsPendingAndRetryConverges() throws Exception{
        String space=space("bind");
        var source=source(space,"DUPLICATE","12.00","CNY");
        bindDown=true;
        String id=create(space,source,null).json().path("id").asText();
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from claim_binding where case_id=?::uuid",
            String.class,id))).isEqualTo("PENDING_BIND");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from binding_work where space=?",
            Integer.class,space))).isEqualTo(1);
        // 未绑定准入不能送审（不伪造成功）。
        assertThat(submit(space,id,0).status()).isEqualTo(409);

        bindDown=false;
        worker.retrySpace(space);
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from claim_binding where case_id=?::uuid",
            String.class,id))).isEqualTo("BOUND");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from binding_work where space=?",
            Integer.class,space))).isZero();
        assertThat(submit(space,id,0).status()).isEqualTo(200);
    }

    @Test void unavailableAuditCreatesNothing() throws Exception{
        String space=space("down");
        var source=source(space,"DUPLICATE","9.00","CNY");
        auditDown=true;
        var response=post("/internal/dispute/cases",createBody(source,null),"alice",space,"LOGISTICS",
            "DISPUTE_CASE_CREATE");
        assertThat(response.status()).isEqualTo(503);
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from dispute_case where space=?",
            Integer.class,space))).isZero();
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from confirmed_difference where space=?",
            Integer.class,space))).isZero();
        auditDown=false;
    }

    @Test void releaseFailureStaysPendingThenRetries() throws Exception{
        String space=space("release");
        var source=source(space,"DUPLICATE","33.00","CNY");
        String id=create(space,source,null).json().path("id").asText();
        auditDown=true;
        assertThat(post("/internal/dispute/cases/"+id+"/cancel",Json.write(Map.of("version",0,"reason","客户撤回")),
            "alice",space,"LOGISTICS","DISPUTE_CASE_CANCEL").status()).isEqualTo(200);
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from claim_binding where case_id=?::uuid",
            String.class,id))).isEqualTo("RELEASE_PENDING");
        auditDown=false;
        worker.retrySpace(space);
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from claim_binding where case_id=?::uuid",
            String.class,id))).isEqualTo("RELEASED");
        assertThat(GUARDS.values()).anyMatch(guard->"RELEASED".equals(guard.state));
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
    Response create(String space,Source source,String attemptKey) throws Exception{
        var response=post("/internal/dispute/cases",createBody(source,attemptKey),"alice",space,"LOGISTICS",
            "DISPUTE_CASE_CREATE");
        assertThat(response.status()).isEqualTo(200);
        return response;
    }
    Response submit(String space,String id,long version) throws Exception{
        return post("/internal/dispute/cases/"+id+"/submit",Json.write(Map.of("version",version)),
            "alice",space,"LOGISTICS","DISPUTE_CASE_SUBMIT");
    }
}
