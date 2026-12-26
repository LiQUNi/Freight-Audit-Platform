package com.example.freightaudit.dispute;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.UUID;

/** Explicit read model for the case list; mirrors the former JDBC row exactly. */
public record CaseListRow(UUID id, String status, String caseSource, Long version, Timestamp updatedAt, String title,
        String createdBy, String submittedBy, String trackingSnapshot, String trackingId, UUID runId, BigDecimal claim,
        String currency, BigDecimal accepted, BigDecimal rejected, String decisionReference, BigDecimal paid,
        Long allocations) {
}
