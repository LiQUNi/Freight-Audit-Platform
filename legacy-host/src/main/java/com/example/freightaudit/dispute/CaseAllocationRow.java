package com.example.freightaudit.dispute;

import java.math.BigDecimal;
import java.util.UUID;

/** Allocation read model: latest charge revision per charge line, never one row per revision. */
public record CaseAllocationRow(UUID id, BigDecimal amount, String state, UUID differenceId, String obligationKey,
        BigDecimal confirmedAmount, String reason, UUID chargeLineId, String externalLineId, String statementNumber,
        String feeCode, BigDecimal originalAmount, Integer revision, String trackingNormalized) {
}
