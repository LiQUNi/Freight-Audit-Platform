package com.example.freightaudit.dispute;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.UUID;

/** Explicit read model for one case; null columns stay null instead of primitive defaults. */
public record CaseDetailRow(UUID id, String status, String caseSource, Long version, Timestamp updatedAt, String title,
        String createdBy, String submittedBy, String returnedReason, String approvedBy, Timestamp approvedAt,
        Timestamp registeredAt, String registeredReference, Timestamp closedAt, String closeReason,
        Timestamp reopenedAt, String reopenReason, String trackingSnapshot, String trackingId, UUID runId,
        BigDecimal claim, String currency, BigDecimal accepted, BigDecimal rejected, String decisionReference,
        BigDecimal paid) {
}
