package com.example.freightaudit.audit.reconciliation;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public record AuditResult(String trackingId, String carrier, String channel, String currency,
        String scanDate, String status, String priority, BigDecimal expected, BigDecimal billed,
        BigDecimal variance, BigDecimal recoverable, List<Finding> findings, Map<String,Object> evidence,
        List<String> qualityIssues) {
    public record Finding(String code, BigDecimal amount, String evidence) {}
}
