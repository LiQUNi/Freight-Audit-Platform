package com.example.freightaudit.dispute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.freightaudit.dispute.domain.BindingRetryWorker;
import com.example.freightaudit.dispute.domain.CaseRepository;
import com.example.freightaudit.dispute.domain.ClaimBindingRepository;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.TenantContext;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * P5-B / P5-01：建案写入、准入绑定事实与绑定补偿的 Mapper 等价（真实 PG + 真实 HTTP stub）。
 * 断言以数据库净结果为准：案件/占用/绑定/待办/事件必须同一事务落库，失败不得残留。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class CaseBindingMigrationTest extends DisputeTestSupport {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){datasource(registry);}

    @Autowired CaseRepository cases;
    @Autowired ClaimBindingRepository bindings;
    @Autowired BindingRetryWorker worker;

    @BeforeEach void clear(){reset();}

    TenantContext tenant(String space){return new TenantContext("alice",space,"LOGISTICS");}

    @Test void createPersistsCaseAllocationBindingAndEvent(){
        String space=space("create");
        var source=source(space,"DUPLICATE","12.00","CNY");
        var result=cases.create(tenant(space),source.assessment(),null,"CN-1 BASE 差额","账单高于合同应收",null);
        UUID id=(UUID)result.get("id");
        assertThat(result.get("binding")).isEqualTo("BOUND");
        assertThat(result.get("existing")).isNull();

        var row=asTenant(space,()->jdbc.queryForMap("""
            select status,version,case_source,origin,currency,claim_amount,title,created_by,tracking_snapshot,evidence_digest
            from dispute_case where space=? and id=?
            """,space,id));
        assertThat(row.get("status")).isEqualTo("DRAFT");
        assertThat(((Number)row.get("version")).longValue()).isZero();
        assertThat(row.get("case_source")).isEqualTo("RELATION");
        assertThat(row.get("origin")).isEqualTo("RUNTIME");
        assertThat(row.get("currency")).isEqualTo("CNY");
        assertThat(row.get("claim_amount").toString()).isEqualTo("12.00");
        assertThat(row.get("title")).isEqualTo("CN-1 BASE 差额");
        assertThat(row.get("created_by")).isEqualTo("alice");
        assertThat(row.get("tracking_snapshot")).isEqualTo("CN-1");
        assertThat(String.valueOf(row.get("evidence_digest"))).hasSize(64);

        var allocation=asTenant(space,()->jdbc.queryForMap(
            "select id,state,amount,difference_id from case_allocation where space=? and case_id=?",space,id));
        assertThat(allocation.get("state")).isEqualTo("RESERVED");
        assertThat(allocation.get("amount").toString()).isEqualTo("12.00");
        assertThat(allocation.get("difference_id")).isNotNull();

        var binding=asTenant(space,()->jdbc.queryForMap(
            "select claim_key,attempt_key,allocation_id,source_version,guard_token,state from claim_binding where space=? and case_id=?",
            space,id));
        assertThat(binding.get("state")).isEqualTo("BOUND");
        assertThat(((Number)binding.get("source_version")).longValue()).isEqualTo(3L);
        assertThat(binding.get("guard_token")).isEqualTo("tok");
        assertThat(String.valueOf(binding.get("claim_key"))).startsWith("sha256:");
        assertThat(binding.get("attempt_key")).isEqualTo("a:"+source.assessment());
        assertThat(binding.get("allocation_id")).isEqualTo(allocation.get("id"));
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from binding_work where space=?",Integer.class,space)))
            .isZero();

        String detail=asTenant(space,()->jdbc.queryForObject(
            "select detail::text from dispute_event where space=? and action='CASE_CREATED'",String.class,space));
        assertThat(detail).contains(source.assessment().toString());
        assertThat(detail).contains("\"amount\": \"12.00\"");
        assertThat(detail).contains("\"currency\": \"CNY\"");
        assertThat(detail).contains(String.valueOf(binding.get("claim_key")));
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select actor from dispute_event where space=? and action='CASE_CREATED'",String.class,space))).isEqualTo("alice");
    }

    @Test void sameAttemptIsIdempotentAndReplayAfterCancelCreatesNewCase(){
        String space=space("attempt");
        var source=source(space,"DUPLICATE","15.00","CNY");
        var first=cases.create(tenant(space),source.assessment(),null,"案件一","差价", "att-1");
        UUID firstId=(UUID)first.get("id");
        var second=cases.create(tenant(space),source.assessment(),null,"案件一","差价","att-1");
        assertThat(second.get("id")).isEqualTo(firstId);
        assertThat(second.get("existing")).isEqualTo(true);
        assertThat(second.get("binding")).isEqualTo("BOUND");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from dispute_case where space=?",Integer.class,space)))
            .isEqualTo(1);
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from case_allocation where space=?",Integer.class,space)))
            .isEqualTo(1);

        asTenant(space,()->jdbc.update("update dispute_case set status='CANCELLED' where space=? and id=?",space,firstId));
        asTenant(space,()->jdbc.update("update case_allocation set state='RELEASED' where space=? and case_id=?",space,firstId));
        GUARDS.values().forEach(guard->{if("BOUND".equals(guard.state))guard.state="RELEASED";});
        var third=cases.create(tenant(space),source.assessment(),null,"案件二","重新建案","att-1");
        UUID thirdId=(UUID)third.get("id");
        assertThat(thirdId).isNotEqualTo(firstId);
        assertThat(third.get("binding")).isEqualTo("BOUND");
        assertThat(asTenant(space,()->jdbc.queryForObject("select attempt_key from claim_binding where space=? and case_id=?",
            String.class,space,thirdId))).startsWith("a:"+source.assessment()+":");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from claim_binding where space=?",Integer.class,space)))
            .isEqualTo(2);
    }

    @Test void businessBindFailureCompensatesCaseAndReleasesGuard(){
        String space=space("comp");
        var source=source(space,"DUPLICATE","20.00","CNY");
        bindFailStatus=409;
        assertThatThrownBy(()->cases.create(tenant(space),source.assessment(),null,"案件","差价",null))
            .isInstanceOf(DisputeApiException.class)
            .satisfies(failure->assertThat(((DisputeApiException)failure).status()).isEqualTo(409));
        bindFailStatus=null;

        var row=asTenant(space,()->jdbc.queryForMap(
            "select status,version,returned_reason from dispute_case where space=?",space));
        assertThat(row.get("status")).isEqualTo("CANCELLED");
        assertThat(((Number)row.get("version")).longValue()).isEqualTo(1L);
        assertThat(String.valueOf(row.get("returned_reason"))).contains("准入绑定失败");
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from case_allocation where space=?",String.class,space)))
            .isEqualTo("RELEASED");
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from claim_binding where space=?",String.class,space)))
            .isEqualTo("RELEASED");
        String detail=asTenant(space,()->jdbc.queryForObject(
            "select detail::text from dispute_event where space=? and action='CASE_CANCELLED'",String.class,space));
        assertThat(detail).contains("\"compensation\": true");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from binding_work where space=?",Integer.class,space)))
            .isZero();
        assertThat(GUARDS.values()).anyMatch(guard->"RELEASED".equals(guard.state));
    }

    @Test void retryWorkerConvergesPendingBindAndClearsWork(){
        String space=space("retry");
        var source=source(space,"DUPLICATE","18.00","CNY");
        bindDown=true;
        var created=cases.create(tenant(space),source.assessment(),null,"案件","差价",null);
        UUID id=(UUID)created.get("id");
        assertThat(created.get("binding")).isEqualTo("PENDING_BIND");
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from claim_binding where space=? and case_id=?",
            String.class,space,id))).isEqualTo("PENDING_BIND");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from binding_work where space=?",Integer.class,space)))
            .isEqualTo(1);
        assertThat(bindings.spacesWithPending()).contains(space);
        assertThat(bindings.byCase(tenant(space),id)).hasSize(1);
        assertThat(bindings.byAttempt(tenant(space),"a:"+source.assessment()).state()).isEqualTo("PENDING_BIND");
        assertThat(bindings.byClaim(tenant(space),bindings.byCase(tenant(space),id).getFirst().claimKey()).state())
            .isEqualTo("PENDING_BIND");

        bindDown=false;
        worker.retrySpace(space);
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from claim_binding where space=? and case_id=?",
            String.class,space,id))).isEqualTo("BOUND");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from binding_work where space=?",Integer.class,space)))
            .isZero();
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select count(*) from dispute_event where space=? and action='CLAIM_BOUND_RETRIED'",Integer.class,space)))
            .isEqualTo(1);
        assertThat(GUARDS.values()).anyMatch(guard->"BOUND".equals(guard.state));

        asTenant(space,()->jdbc.update("update claim_binding set state='RELEASE_PENDING',release_reason='案件取消' where space=? and case_id=?",
            space,id));
        worker.retrySpace(space);
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from claim_binding where space=? and case_id=?",
            String.class,space,id))).isEqualTo("RELEASED");
    }

    @Test void admissionBindingRowsDriveSubmitRefusal(){
        String space=space("admission");
        var source=source(space,"DUPLICATE","11.00","CNY");
        var created=cases.create(tenant(space),source.assessment(),null,"案件","差价",null);
        UUID id=(UUID)created.get("id");
        Map<String,Object> counts=asTenant(space,()->jdbc.queryForMap("""
            select (select count(*) from claim_binding where space=? and case_id=? and state<>'RELEASED') as live,
             (select count(*) from claim_binding where space=? and case_id=? and state='RELEASED') as released
            """,space,id,space,id));
        assertThat(((Number)counts.get("live")).intValue()).isEqualTo(1);
        assertThat(((Number)counts.get("released")).intValue()).isZero();

        asTenant(space,()->jdbc.update("update claim_binding set state='RELEASED' where space=? and case_id=?",space,id));
        var failure=org.junit.jupiter.api.Assertions.assertThrows(DisputeApiException.class,
            ()->cases.submit(tenant(space),id,0));
        assertThat(failure.status()).isEqualTo(409);
        assertThat(failure.getMessage()).contains("缺少索赔准入绑定");
    }
}
