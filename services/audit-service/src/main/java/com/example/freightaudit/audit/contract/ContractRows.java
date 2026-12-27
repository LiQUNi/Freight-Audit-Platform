package com.example.freightaudit.audit.contract;

import java.util.LinkedHashMap;
import java.util.Map;

/** Maps the read model back to the unchanged {@code GET /api/tariffs} item shape. */
public final class ContractRows {
    private ContractRows() {
    }

    public static Map<String, Object> listItem(ContractVersionRow row) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", row.id());
        out.put("terms", row.terms());
        out.put("status", row.status());
        out.put("revision_no", row.revisionNo());
        out.put("supersedes_id", row.supersedesId());
        out.put("published_at", row.publishedAt());
        out.put("published_by", row.publishedBy());
        out.put("withdrawn_at", row.withdrawnAt());
        out.put("author", row.author());
        out.put("candidate_id", row.candidateId());
        out.put("route", row.route());
        out.put("service", row.service());
        out.put("currency", row.currency());
        out.put("submitted_at", row.submittedAt());
        out.put("reviewed_at", row.reviewedAt());
        out.put("return_reason", row.returnReason());
        out.put("source_filename", row.sourceFilename());
        out.put("parse_status", row.parseStatus());
        out.put("evidence_required", row.evidenceRequired());
        out.put("previous_terms", row.previousTerms());
        out.put("previous_revision", row.previousRevision());
        out.put("evidence_reviewed", row.evidenceReviewed());
        return out;
    }
}
