package com.example.freightaudit.dispute;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.UUID;

/** Refund entry read model; reversal rows keep negative amounts and their origin entry. */
public record RefundEntryRow(UUID id, String reference, BigDecimal amount, UUID reversalOf, String actor, String note,
        Timestamp createdAt, Boolean reversed) {
}
