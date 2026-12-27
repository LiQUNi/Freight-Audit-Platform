package com.example.freightaudit.audit.reconciliation;

import com.example.freightaudit.audit.contract.ContractTerms;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Deterministic standard-parcel rating for one confirmed shipment revision and one
 * published contract version. No defaults: every charge parameter comes from the
 * reviewed contract, and amounts stay in whole cents until displayed.
 */
public final class ParcelRating {
    public record Facts(BigDecimal scaleGrams, BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
            boolean remoteAuthorized, boolean cancelledBeforeHandover) {}

    public record Obligation(String feeCode, int amountCents, ObjectNode formula) {}

    public record Result(BigDecimal dimensionalGrams, BigDecimal chargeableGrams, int steps,
            int weightBaseCents, Integer remoteCents, int peakCents, List<Obligation> obligations,
            String text, boolean cancelled) {
        public int totalCents() {
            return obligations.stream().mapToInt(Obligation::amountCents).sum();
        }
    }

    private ParcelRating() {}

    public static Result rate(ContractTerms terms, Facts facts) {
        if (facts == null || facts.scaleGrams() == null || facts.lengthCm() == null
                || facts.widthCm() == null || facts.heightCm() == null)
            throw new IllegalArgumentException("交运事实不完整，无法计价");
        if (facts.scaleGrams().signum() <= 0 || facts.lengthCm().signum() <= 0
                || facts.widthCm().signum() <= 0 || facts.heightCm().signum() <= 0)
            throw new IllegalArgumentException("重量与尺寸必须为正数");
        if (terms == null) throw new IllegalArgumentException("缺少已发布合同版本，不能计价");
        requireRateable(terms);

        BigDecimal dimensional = facts.lengthCm().multiply(facts.widthCm()).multiply(facts.heightCm())
            .multiply(BigDecimal.valueOf(1000))
            .divide(BigDecimal.valueOf(terms.divisor()), 6, RoundingMode.HALF_UP);
        BigDecimal chargeable = facts.scaleGrams().max(dimensional);
        int steps = chargeable.compareTo(BigDecimal.valueOf(terms.firstGrams())) <= 0 ? 0
            : chargeable.subtract(BigDecimal.valueOf(terms.firstGrams()))
                .divide(BigDecimal.valueOf(terms.stepGrams()), 0, RoundingMode.CEILING).intValueExact();
        int weightBase = terms.firstCents() + steps * terms.stepCents();
        Integer remote = terms.remoteAuthorized() && facts.remoteAuthorized() ? terms.remoteFeeCents() : null;
        int peakBase = ContractTerms.PEAK_WEIGHT_PLUS_REMOTE.equals(terms.peakBase())
            ? weightBase + (remote == null ? 0 : remote) : weightBase;
        int peak = BigDecimal.valueOf(peakBase).multiply(BigDecimal.valueOf(terms.peakBps()))
            .divide(BigDecimal.valueOf(10000), 0, RoundingMode.HALF_UP).intValueExact();

        List<Obligation> obligations = new ArrayList<>();
        String text;
        if (facts.cancelledBeforeHandover()) {
            text = "交运前已取消标签，合同应收为 0";
        } else {
            if (ContractTerms.PEAK_BUNDLED.equals(terms.peakBillingMode())) {
                obligations.add(new Obligation("BASE", weightBase + peak, formula(terms, facts, dimensional, chargeable,
                    steps, weightBase, remote, peak, "基础费 " + yuan(weightBase) + " + 旺季费 " + yuan(peak) + " 合并为 BASE")));
                text = "计费重 " + chargeable.stripTrailingZeros().toPlainString() + " 克（体积重 "
                    + dimensional.stripTrailingZeros().toPlainString() + " 克），首重 " + terms.firstGrams() + " 克 "
                    + yuan(terms.firstCents()) + " 元，续重 " + steps + " × " + terms.stepGrams() + " 克 "
                    + yuan(terms.stepCents()) + " 元，旺季费 " + yuan(peak) + " 元并入 BASE";
            } else {
                obligations.add(new Obligation("BASE", weightBase, formula(terms, facts, dimensional, chargeable,
                    steps, weightBase, remote, peak, "基础费 " + yuan(weightBase) + " 元")));
                if (peak > 0 || terms.peakBps() > 0)
                    obligations.add(new Obligation("PEAK", peak, formula(terms, facts, dimensional, chargeable,
                        steps, weightBase, remote, peak, "旺季费 " + yuan(peak) + " 元单列，基数 "
                            + (ContractTerms.PEAK_WEIGHT_PLUS_REMOTE.equals(terms.peakBase()) ? "重量基础费+已授权偏远费" : "重量基础费"))));
                text = "计费重 " + chargeable.stripTrailingZeros().toPlainString() + " 克（体积重 "
                    + dimensional.stripTrailingZeros().toPlainString() + " 克），基础费 " + yuan(weightBase)
                    + " 元，旺季费 " + yuan(peak) + " 元单列";
            }
            if (remote != null) {
                obligations.add(new Obligation("REMOTE", remote, formula(terms, facts, dimensional, chargeable,
                    steps, weightBase, remote, peak, "已确认偏远授权，偏远费 " + yuan(remote) + " 元")));
                text = text + "，偏远费 " + yuan(remote) + " 元";
            }
        }
        return new Result(dimensional, chargeable, steps, weightBase, remote, peak, obligations, text,
            facts.cancelledBeforeHandover());
    }

    /** Arithmetic envelope only: publication already fixed the business meaning. */
    private static void requireRateable(ContractTerms terms) {
        if(!ContractTerms.CURRENCY.equals(terms.currency()))
            throw new IllegalArgumentException("当前规则只支持人民币合同，请转人工");
        if(terms.divisor()<1) throw new IllegalArgumentException("体积除数必须为正整数");
        if(terms.firstGrams()<1||terms.stepGrams()<1) throw new IllegalArgumentException("首重与续重克数必须为正整数");
        if(terms.firstCents()<0||terms.stepCents()<0) throw new IllegalArgumentException("基础费金额不能为负");
        if(terms.remoteAuthorized()) {
            if(terms.remoteFeeCents()<0) throw new IllegalArgumentException("偏远费金额不能为负");
        } else if(terms.remoteFeeCents()!=0) {
            throw new IllegalArgumentException("未授权偏远费时金额必须为0");
        }
        if(terms.peakBps()<0||terms.peakBps()>10000) throw new IllegalArgumentException("旺季费率须在0至10000基点之间");
        if(!ContractTerms.PEAK_BASES.contains(terms.peakBase())) throw new IllegalArgumentException("旺季费计算基数不受支持");
        if(!ContractTerms.PEAK_MODES.contains(terms.peakBillingMode())) throw new IllegalArgumentException("旺季费账单呈现方式不受支持");
    }

    private static ObjectNode formula(ContractTerms terms, Facts facts, BigDecimal dimensional, BigDecimal chargeable,
            int steps, int weightBase, Integer remote, int peak, String text) {
        var node = com.example.freightaudit.audit.Json.MAPPER.createObjectNode();
        node.put("text", text);
        node.put("contract", terms.contract());
        node.put("route", terms.route());
        node.put("service", terms.service());
        node.put("currency", terms.currency());
        node.put("period", terms.from() + " ~ " + terms.through());
        node.put("divisor", terms.divisor());
        node.put("scaleGrams", facts.scaleGrams());
        node.put("dimensionalGrams", dimensional);
        node.put("chargeableGrams", chargeable);
        node.put("firstGrams", terms.firstGrams());
        node.put("stepGrams", terms.stepGrams());
        node.put("steps", steps);
        node.put("firstCents", terms.firstCents());
        node.put("stepCents", terms.stepCents());
        node.put("weightBaseCents", weightBase);
        node.put("remoteAuthorized", terms.remoteAuthorized() && facts.remoteAuthorized());
        node.put("remoteFeeCents", remote == null ? 0 : remote);
        node.put("peakBps", terms.peakBps());
        node.put("peakBase", terms.peakBase());
        node.put("peakBillingMode", terms.peakBillingMode());
        node.put("peakCents", peak);
        node.put("rounding", terms.rounding());
        return node;
    }

    public static String yuan(int cents) {
        return BigDecimal.valueOf(cents).movePointLeft(2).setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }
}
