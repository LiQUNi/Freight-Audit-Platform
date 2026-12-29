package com.example.freightaudit.dispute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.freightaudit.dispute.domain.CaseRepository;
import com.example.freightaudit.dispute.domain.LegacyCaseRepository;
import com.example.freightaudit.dispute.domain.RecoveryRepository;
import com.example.freightaudit.dispute.security.TenantContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * P5-D / P5-03：最终回执、到账、冲正、余额与批量导入的 Mapper 等价（真实 PG）。
 * 资金事实以数据库净结果判定：币种精度、核销余额、同 reference 幂等与整批回滚都不得放宽。
 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class CaseSettlementMigrationTest extends DisputeTestSupport {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){datasource(registry);}

    @Autowired CaseRepository cases;
    @Autowired LegacyCaseRepository legacy;
    @Autowired RecoveryRepository recovery;

    @BeforeEach void clear(){reset();}

    TenantContext logistics(String space){return new TenantContext("alice",space,"LOGISTICS");}
    TenantContext reviewer(String space){return new TenantContext("carol",space,"REVIEWER");}
    TenantContext cashier(String space){return new TenantContext("dana",space,"CASHIER");}

    /** 已登记（REGISTERED）的关系案件，金额 claim。 */
    UUID registeredCase(String space,String claim){
        var source=source(space,"DUPLICATE",claim,"CNY");
        UUID id=(UUID)cases.create(logistics(space),source.assessment(),null,"案件","差价",null).get("id");
        cases.submit(logistics(space),id,0);
        cases.approve(reviewer(space),id,1);
        cases.register(reviewer(space),id,2,"REF-1");
        return id;
    }
    BigDecimal paid(String space,UUID id){
        return asTenant(space,()->jdbc.queryForObject(
            "select coalesce(sum(amount),0) from refund_entry where space=? and case_id=?",BigDecimal.class,space,id));
    }
    UUID entry(String space,String reference){
        return asTenant(space,()->jdbc.queryForObject(
            "select id from refund_entry where space=? and reference=?",UUID.class,space,reference));
    }

    @Test void decisionPaymentAndReversalConserveAmounts(){
        String space=space("settle");
        UUID id=registeredCase(space,"12.00");

        cases.decision(reviewer(space),id,"D-1",new BigDecimal("8.00"),"承运商认可部分");
        var decision=asTenant(space,()->jdbc.queryForMap(
            "select reference,accepted,rejected,reason,actor from carrier_decision where space=? and case_id=?",space,id));
        assertThat(decision.get("reference")).isEqualTo("D-1");
        assertThat((BigDecimal)decision.get("accepted")).isEqualByComparingTo("8.00");
        assertThat((BigDecimal)decision.get("rejected")).isEqualByComparingTo("4.00");
        assertThat(decision.get("actor")).isEqualTo("carol");
        assertThat(asTenant(space,()->jdbc.queryForObject("select status from dispute_case where space=? and id=?",
            String.class,space,id))).isEqualTo("IN_PROGRESS");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from dispute_event where space=? and action='DECISION'",
            Integer.class,space))).isEqualTo(1);

        assertThat(cases.decision(reviewer(space),id,"D-1",new BigDecimal("8.00"),"承运商认可部分"))
            .containsEntry("duplicate",true);
        assertThatThrownBy(()->cases.decision(reviewer(space),id,"D-2",new BigDecimal("9.00"),"改写"))
            .isInstanceOf(java.util.ConcurrentModificationException.class);

        cases.payment(cashier(space),id,"P-1",new BigDecimal("5.00"),"首笔到账");
        assertThat(paid(space,id)).isEqualByComparingTo("5.00");
        assertThat(cases.payment(cashier(space),id,"P-1",new BigDecimal("5.00"),"首笔到账"))
            .containsEntry("duplicate",true);
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from refund_entry where space=? and case_id=?",
            Integer.class,space,id))).isEqualTo(1);

        UUID first=entry(space,"P-1");
        var reversed=cases.reverse(cashier(space),id,first,"R-1",new BigDecimal("2.00"),"部分冲正");
        assertThat(reversed).containsEntry("reopened",false);
        assertThat(paid(space,id)).isEqualByComparingTo("3.00");
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select count(*) from refund_entry where space=? and case_id=?",Integer.class,space,id))).isEqualTo(2);
        assertThat(cases.reverse(cashier(space),id,first,"R-1",new BigDecimal("2.00"),"部分冲正"))
            .containsEntry("duplicate",true);
        assertThatThrownBy(()->cases.reverse(cashier(space),id,first,"R-2",new BigDecimal("6.00"),"超额冲正"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from dispute_event where space=? and action='REVERSAL'",
            Integer.class,space))).isEqualTo(1);
    }

    @Test void closeRequiresNetEqualsAcceptedAndReversalReopens(){
        String space=space("close");
        UUID id=registeredCase(space,"12.00");
        cases.decision(reviewer(space),id,"D-1",new BigDecimal("8.00"),"认可部分");
        cases.payment(cashier(space),id,"P-1",new BigDecimal("5.00"),"部分到账");

        assertThatThrownBy(()->cases.close(reviewer(space),id,4,"结案"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("净到账与认可金额不一致");
        assertThat(asTenant(space,()->jdbc.queryForObject("select status from dispute_case where space=? and id=?",
            String.class,space,id))).isEqualTo("IN_PROGRESS");

        cases.payment(cashier(space),id,"P-2",new BigDecimal("3.00"),"余额到账");
        cases.close(reviewer(space),id,4,"净额一致结案");
        var closed=asTenant(space,()->jdbc.queryForMap(
            "select status,version,closed_at,close_reason from dispute_case where space=? and id=?",space,id));
        assertThat(closed.get("status")).isEqualTo("CLOSED");
        assertThat(((Number)closed.get("version")).longValue()).isEqualTo(5L);
        assertThat(closed.get("closed_at")).isNotNull();
        assertThat(closed.get("close_reason")).isEqualTo("净额一致结案");

        UUID first=entry(space,"P-1");
        var reverted=cases.reverse(cashier(space),id,first,"R-1",new BigDecimal("5.00"),"客户退汇");
        assertThat(reverted).containsEntry("reopened",true);
        var reopened=asTenant(space,()->jdbc.queryForMap(
            "select status,version,reopened_at,reopen_reason,closed_at,close_reason from dispute_case where space=? and id=?",
            space,id));
        assertThat(reopened.get("status")).isEqualTo("IN_PROGRESS");
        assertThat(((Number)reopened.get("version")).longValue()).isEqualTo(6L);
        assertThat(reopened.get("reopened_at")).isNotNull();
        assertThat(reopened.get("reopen_reason")).isEqualTo("客户退汇");
        assertThat(reopened.get("closed_at")).isNull();
        assertThat(reopened.get("close_reason")).isNull();
        assertThat(paid(space,id)).isEqualByComparingTo("3.00");
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select count(*) from dispute_event where space=? and action='CASE_REOPENED'",Integer.class,space))).isEqualTo(1);
    }

    @Test void paymentCannotExceedAcceptedAmount(){
        String space=space("over");
        UUID id=registeredCase(space,"12.00");
        cases.decision(reviewer(space),id,"D-1",new BigDecimal("8.00"),"认可部分");
        assertThatThrownBy(()->cases.payment(cashier(space),id,"P-1",new BigDecimal("9.00"),"超额到账"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("待核销余额");
        assertThat(paid(space,id)).isEqualByComparingTo("0");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from refund_entry where space=?",
            Integer.class,space))).isZero();
    }

    @Test void legacyRecoveryBalancesAndBatchImportAreAtomic(){
        String space=space("legacy");
        UUID run=UUID.randomUUID();
        result(space,run,"1Z-R","30.00","CNY",none());
        var opened=legacy.open(logistics(space),run,"1Z-R");
        UUID id=(UUID)opened.get("id");
        legacy.edit(logistics(space),id,0,"函件草稿");
        legacy.submit(new TenantContext("dave",space,"REVIEWER"),id,1);
        assertThat(asTenant(space,()->jdbc.queryForObject("select status from dispute_case where space=? and id=?",
            String.class,space,id))).isEqualTo("DISPUTE_SENT");

        var selected=recovery.balances(logistics(space));
        @SuppressWarnings("unchecked") var casesList=(List<java.util.Map<String,Object>>)selected.get("cases");
        assertThat(casesList).hasSize(1);
        assertThat((BigDecimal)casesList.getFirst().get("requested")).isEqualByComparingTo("30.00");
        assertThat(casesList.getFirst().get("accepted")).isNull();
        assertThat((BigDecimal)casesList.getFirst().get("paid")).isEqualByComparingTo("0");

        recovery.decision(reviewer(space),id,"CNY","D-1",new BigDecimal("20.00"),"认可部分");
        var afterDecision=recovery.balances(logistics(space));
        @SuppressWarnings("unchecked") var totals=(List<java.util.Map<String,Object>>)afterDecision.get("totals");
        assertThat((BigDecimal)totals.getFirst().get("accepted")).isEqualByComparingTo("20.00");
        assertThat((BigDecimal)totals.getFirst().get("remaining")).isEqualByComparingTo("20.00");

        var imported=recovery.importPayments(logistics(space),id,List.of(
            new RecoveryRepository.Payment("CNY","IP-1",new BigDecimal("10.00"),"导入一"),
            new RecoveryRepository.Payment("CNY","IP-2",new BigDecimal("10.00"),"导入二")));
        assertThat(imported).containsEntry("accepted",2).containsEntry("duplicates",0);
        assertThat(paid(space,id)).isEqualByComparingTo("20.00");
        assertThat(asTenant(space,()->jdbc.queryForObject(
            "select count(*) from dispute_event where space=? and action='REFUND_IMPORT'",Integer.class,space))).isEqualTo(1);

        var replay=recovery.importPayments(logistics(space),id,List.of(
            new RecoveryRepository.Payment("CNY","IP-1",new BigDecimal("10.00"),"导入一")));
        assertThat(replay).containsEntry("accepted",0).containsEntry("duplicates",1);

        int before=asTenant(space,()->jdbc.queryForObject("select count(*) from refund_entry where space=?",
            Integer.class,space));
        assertThatThrownBy(()->recovery.importPayments(logistics(space),id,List.of(
            new RecoveryRepository.Payment("CNY","IP-3",new BigDecimal("1.00"),"超余额"),
            new RecoveryRepository.Payment("CNY","IP-4",new BigDecimal("5.00"),"再超余额"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("整批未入账");
        assertThat(asTenant(space,()->jdbc.queryForObject("select count(*) from refund_entry where space=?",
            Integer.class,space))).isEqualTo(before);
        assertThat(recovery.balances(logistics(space)).get("entries")).isNotNull();
    }
}
