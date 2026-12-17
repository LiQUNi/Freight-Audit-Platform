package com.example.freightaudit.dispute;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Display adapter from explicit rows back to the unchanged case API shape. Key order,
 * BigDecimal normalisation, tracking fallback and the legacy DISPUTE_SENT label stay
 * exactly as the previous JDBC {@code decorate} produced them.
 */
public final class CaseRows {
    private CaseRows() {
    }

    public static Map<String, Object> listItem(CaseListRow row) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", row.id());
        out.put("status", row.status());
        out.put("case_source", row.caseSource());
        out.put("version", row.version());
        out.put("updated_at", row.updatedAt());
        out.put("title", row.title());
        out.put("created_by", row.createdBy());
        out.put("submitted_by", row.submittedBy());
        out.put("tracking_snapshot", row.trackingSnapshot());
        out.put("tracking_id", row.trackingId());
        out.put("run_id", row.runId());
        out.put("claim", bd(row.claim()));
        out.put("currency", row.currency());
        out.put("accepted", row.accepted());
        out.put("rejected", row.rejected());
        out.put("decision_reference", row.decisionReference());
        out.put("paid", bd(row.paid()));
        out.put("allocations", row.allocations());
        decorate(out);
        return out;
    }

    public static Map<String, Object> detail(CaseDetailRow row, List<CaseAllocationRow> allocations,
            List<RefundEntryRow> entries) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", row.id());
        out.put("status", row.status());
        out.put("case_source", row.caseSource());
        out.put("version", row.version());
        out.put("updated_at", row.updatedAt());
        out.put("title", row.title());
        out.put("created_by", row.createdBy());
        out.put("submitted_by", row.submittedBy());
        out.put("returned_reason", row.returnedReason());
        out.put("approved_by", row.approvedBy());
        out.put("approved_at", row.approvedAt());
        out.put("registered_at", row.registeredAt());
        out.put("registered_reference", row.registeredReference());
        out.put("closed_at", row.closedAt());
        out.put("close_reason", row.closeReason());
        out.put("reopened_at", row.reopenedAt());
        out.put("reopen_reason", row.reopenReason());
        out.put("tracking_snapshot", row.trackingSnapshot());
        out.put("tracking_id", row.trackingId());
        out.put("run_id", row.runId());
        out.put("claim", bd(row.claim()));
        out.put("currency", row.currency());
        out.put("accepted", row.accepted());
        out.put("rejected", row.rejected());
        out.put("decision_reference", row.decisionReference());
        out.put("paid", bd(row.paid()));
        decorate(out);
        out.put("allocations", allocations.stream().map(CaseRows::allocation).toList());
        out.put("entries", entries.stream().map(CaseRows::entry).toList());
        return out;
    }

    static Map<String, Object> allocation(CaseAllocationRow row) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", row.id());
        out.put("amount", row.amount());
        out.put("state", row.state());
        out.put("difference_id", row.differenceId());
        out.put("obligation_key", row.obligationKey());
        out.put("confirmed_amount", row.confirmedAmount());
        out.put("reason", row.reason());
        out.put("charge_line_id", row.chargeLineId());
        out.put("external_line_id", row.externalLineId());
        out.put("statement_number", row.statementNumber());
        out.put("fee_code", row.feeCode());
        out.put("original_amount", row.originalAmount());
        out.put("revision", row.revision());
        out.put("tracking_normalized", row.trackingNormalized());
        return out;
    }

    static Map<String, Object> entry(RefundEntryRow row) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", row.id());
        out.put("reference", row.reference());
        out.put("amount", row.amount());
        out.put("reversal_of", row.reversalOf());
        out.put("actor", row.actor());
        out.put("note", row.note());
        out.put("created_at", row.createdAt());
        out.put("reversed", row.reversed());
        return out;
    }

    private static void decorate(Map<String, Object> row) {
        BigDecimal claim = bd(row.get("claim"));
        BigDecimal paid = bd(row.get("paid"));
        row.put("claim", claim);
        row.put("paid", paid);
        BigDecimal target = row.get("accepted") == null ? claim : bd(row.get("accepted"));
        row.put("remaining", target.subtract(paid));
        row.put("pendingReceipt", row.get("accepted") == null && "REGISTERED".equals(row.get("status")));
        Object tracking = row.get("tracking_snapshot");
        row.put("tracking", tracking != null ? tracking : row.get("tracking_id"));
        if ("DISPUTE_SENT".equals(row.get("status"))) row.put("statusLabel", "REGISTERED");
    }

    private static BigDecimal bd(Object value) {
        if (value == null) return BigDecimal.ZERO.setScale(2);
        return value instanceof BigDecimal decimal ? decimal : new BigDecimal(value.toString());
    }
}
