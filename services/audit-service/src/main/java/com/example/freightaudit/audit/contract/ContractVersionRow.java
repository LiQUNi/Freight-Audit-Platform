package com.example.freightaudit.audit.contract;

import java.sql.Date;
import java.sql.Timestamp;
import java.util.UUID;

/**
 * Contract version read model. The first 22 components are the legacy JSON fields; carrier,
 * contract number and the effective window are internal filter columns and are never serialised.
 */
public record ContractVersionRow(UUID id, String terms, String status, Integer revisionNo, UUID supersedesId,
        Timestamp publishedAt, String publishedBy, Timestamp withdrawnAt, String author, UUID candidateId,
        String route, String service, String currency, Timestamp submittedAt, Timestamp reviewedAt,
        String returnReason, String sourceFilename, String parseStatus, Boolean evidenceRequired,
        String previousTerms, Integer previousRevision, Boolean evidenceReviewed, String carrier,
        String contractNumber, Date startDate, Date endDate) {
}
