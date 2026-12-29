package com.example.freightaudit.dispute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.freightaudit.dispute.domain.CaseRepository;
import com.example.freightaudit.dispute.domain.LegacyCaseRepository;
import com.example.freightaudit.dispute.security.TenantContext;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.ConcurrentModificationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * P5-C / P5-02：案件状态机与 LEGACY 审批的 Mapper 等价（真实 PG + 真实 HTTP stub）。
 * 版本 CAS、状态谓词、权限、事件与业务同事务，非法状态/租户一律拒绝且不残留。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class CaseStateMachineMigrationTest extends DisputeTestSupport {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){datasource(registry);}

    @Autowired CaseRepository cases;
    @Autowired LegacyCaseRepository legacy;

    @BeforeEach void clear(){reset();}

    TenantContext tenant(String space){return new TenantContext("alice",space,"LOGISTICS");}
    TenantContext reviewer(String space){return new TenantContext("carol",space,"REVIEWER");}

    UUID createCase(String space,SupportSource source){
        var created=cases.create(tenant(space),source.assessment(),null,"案件","差价",null);
        return (UUID)created.get("id");
    }

    record SupportSource(UUID assessment){}

    SupportSource source(String space,String difference){
        var source=source(space,"DUPLICATE",difference,"CNY");
        return new SupportSource(source.assessment());
    }

    @Test void submitApproveRegisterWriteExpectedRowsAndEvents(){
        String space=space("flow");
        UUID id=createCase(space,source(space,"12.00"));

        cases.submit(tenant(space),id,0);
        var submitted=asTenant(space,()->jdbc.queryForMap(
            "select status,version,submitted_by,submitted_at from dispute_case where space=? and id=?",space,id));
        assertThat(submitted.get("status")).isEqualTo("PENDING_REVIEW");
        assertThat(((Number)submitted.get("version")).longValue()).isEqualTo(1L);
        assertThat(submitted.get("submitted_by")).isEqualTo("alice");
        assertThat(submitted.get("submitted_at")).isNotNull();

        cases.approve(reviewer(space),id,1);
        var approved=asTenant(space,()->jdbc.queryForMap(
            "select status,version,approved_by,approved_at from dispute_case where space=? and id=?",space,id));
        assertThat(approved.get("status")).isEqualTo("APPROVED");
        assertThat(((Number)approved.get("version")).longValue()).isEqualTo(2L);
        assertThat(approved.get("approved_by")).isEqualTo("carol");

        cases.register(reviewer(space),id,2,"REF-1");
        var registered=asTenant(space,()->jdbc.queryForMap(
            "select status,version,registered_reference,registered_at from dispute_case where space=? and id=?",space,id));
        assertThat(registered.get("status")).isEqualTo("REGISTERED");
        assertThat(((Number)registered.get("version")).longValue()).isEqualTo(3L);
        assertThat(registered.get("registered_reference")).isEqualTo("REF-1");
        assertThat(registered.get("registered_at")).isNotNull();
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from case_allocation where space=? and case_id=?",
            String.class,space,id))).isEqualTo("REGISTERED");
        assertThat(asTenant(space,()->jdbc.queryForList(
            "select action from dispute_event where space=? order by created_at",String.class,space)))
            .contains("CASE_CREATED","CASE_SUBMITTED","CASE_APPROVED","CASE_REGISTERED");
    }

    @Test void versionCasAndStatusPredicatesRejectStaleWrites(){
        String space=space("cas");
        UUID id=createCase(space,source(space,"12.00"));

        assertThatThrownBy(()->cases.submit(tenant(space),id,5)).isInstanceOf(ConcurrentModificationException.class);
        assertThat(asTenant(space,()->jdbc.queryForObject("select status from dispute_case where space=? and id=?",
            String.class,space,id))).isEqualTo("DRAFT");
        assertThat(asTenant(space,()->jdbc.queryForObject("select version from dispute_case where space=? and id=?",
            Long.class,space,id))).isZero();

        cases.submit(tenant(space),id,0);
        assertThatThrownBy(()->cases.cancel(tenant(space),id,1,"撤回")).isInstanceOf(IllegalArgumentException.class);
        assertThat(asTenant(space,()->jdbc.queryForObject("select status from dispute_case where space=? and id=?",
            String.class,space,id))).isEqualTo("PENDING_REVIEW");
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from case_allocation where space=? and case_id=?",
            String.class,space,id))).isEqualTo("RESERVED");

        cases.returnCase(reviewer(space),id,1,"材料不足");
        var returned=asTenant(space,()->jdbc.queryForMap(
            "select status,version,returned_reason from dispute_case where space=? and id=?",space,id));
        assertThat(returned.get("status")).isEqualTo("RETURNED");
        assertThat(((Number)returned.get("version")).longValue()).isEqualTo(2L);
        assertThat(returned.get("returned_reason")).isEqualTo("材料不足");
    }

    @Test void cancelReleasesAllocationsAndBindings(){
        String space=space("cancel");
        UUID id=createCase(space,source(space,"9.00"));
        cases.cancel(tenant(space),id,0,"客户撤回");

        var row=asTenant(space,()->jdbc.queryForMap(
            "select status,version,returned_reason from dispute_case where space=? and id=?",space,id));
        assertThat(row.get("status")).isEqualTo("CANCELLED");
        assertThat(((Number)row.get("version")).longValue()).isEqualTo(1L);
        assertThat(row.get("returned_reason")).isEqualTo("客户撤回");
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from case_allocation where space=? and case_id=?",
            String.class,space,id))).isEqualTo("RELEASED");
        assertThat(asTenant(space,()->jdbc.queryForObject("select state from claim_binding where space=? and case_id=?",
            String.class,space,id))).isEqualTo("RELEASED");
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select count(*) from dispute_event where space=? and action='CASE_CANCELLED'",Integer.class,space))).isEqualTo(1);
        assertThat(GUARDS.values()).anyMatch(guard->"RELEASED".equals(guard.state));
    }

    @Test void updateDraftKeepsAmountLimitsAndVersionBump(){
        String space=space("update");
        UUID id=createCase(space,source(space,"12.00"));

        assertThatThrownBy(()->cases.update(tenant(space),id,0,new BigDecimal("99.00"),"改名","降价"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(asTenant(space,()->jdbc.queryForObject("select claim_amount from dispute_case where space=? and id=?",
            BigDecimal.class,space,id))).isEqualByComparingTo("12.00");

        cases.update(tenant(space),id,0,new BigDecimal("8.00"),"新标题","降价");
        var row=asTenant(space,()->jdbc.queryForMap(
            "select claim_amount,title,version,returned_reason from dispute_case where space=? and id=?",space,id));
        assertThat((BigDecimal)row.get("claim_amount")).isEqualByComparingTo("8.00");
        assertThat(row.get("title")).isEqualTo("新标题");
        assertThat(((Number)row.get("version")).longValue()).isEqualTo(1L);
        assertThat(row.get("returned_reason")).isEqualTo("降价");
        assertThat(asTenant(space,()->jdbc.queryForObject("select amount from case_allocation where space=? and case_id=?",
            BigDecimal.class,space,id))).isEqualByComparingTo("8.00");
    }

    @Test void legacyOpenIsIdempotentAndDraftCasHolds(){
        String space=space("legacy");
        UUID run=UUID.randomUUID();
        result(space,run,"1Z-L", "30.00","CNY",none());
        var first=legacy.open(tenant(space),run,"1Z-L");
        var second=legacy.open(tenant(space),run,"1Z-L");
        assertThat(second.get("id")).isEqualTo(first.get("id"));
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from dispute_case where space=? and run_id=?",
            Integer.class,space,run))).isEqualTo(1);

        UUID id=(UUID)first.get("id");
        legacy.edit(tenant(space),id,0,"函件草稿");
        var edited=asTenant(space,()->jdbc.queryForMap(
            "select draft,draft_by,version,status from dispute_case where space=? and id=?",space,id));
        assertThat(edited.get("draft")).isEqualTo("函件草稿");
        assertThat(edited.get("draft_by")).isEqualTo("alice");
        assertThat(((Number)edited.get("version")).longValue()).isEqualTo(1L);
        assertThatThrownBy(()->legacy.edit(tenant(space),id,0,"旧版本覆盖")).isInstanceOf(ConcurrentModificationException.class);

        var letter=legacy.letterData(tenant(space),id);
        assertThat(letter.get("draft")).isEqualTo("函件草稿");
        assertThat(letter.get("requested_amount").toString()).isEqualTo("30.00");
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select count(*) from dispute_event where space=? and action='DRAFT_SAVED'",Integer.class,space))).isEqualTo(1);

        assertThatThrownBy(()->legacy.submit(tenant(space),id,1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("另一人审核");
        legacy.submit(new TenantContext("dave",space,"REVIEWER"),id,1);
        assertThat(asTenant(space,()->jdbc.queryForObject("select status from dispute_case where space=? and id=?",
            String.class,space,id))).isEqualTo("DISPUTE_SENT");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from claim_registration where space=? and case_id=?",
            Integer.class,space,id))).isEqualTo(1);
    }
}
