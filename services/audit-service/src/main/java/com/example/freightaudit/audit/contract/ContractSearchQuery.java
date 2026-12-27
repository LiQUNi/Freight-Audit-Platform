package com.example.freightaudit.audit.contract;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;

/** Validated filters for {@code GET /api/tariffs/search}; mirrors the case search contract. */
public record ContractSearchQuery(String carrier, String contract, String status, LocalDate effectiveOn, int offset,
        int limit) {
    public static final int MAX_LIMIT = 200;
    public static final int DEFAULT_LIMIT = 25;
    public static final Set<String> STATUSES = Set.of(ContractRepository.DRAFT, ContractRepository.IN_REVIEW,
            ContractRepository.RETURNED, ContractRepository.PUBLISHED, ContractRepository.WITHDRAWN,
            ContractRepository.REVISED);

    public static ContractSearchQuery parse(String carrier, String contract, String status, String effectiveOn,
            String offset, String limit) {
        String wantedCarrier = trim(carrier), wantedContract = trim(contract), wantedStatus = trim(status);
        if (wantedCarrier != null && wantedCarrier.length() > 80)
            throw new IllegalArgumentException("承运商编号最多 80 个字符");
        if (wantedContract != null && wantedContract.length() > 80)
            throw new IllegalArgumentException("合同业务号最多 80 个字符");
        if (wantedStatus != null && !STATUSES.contains(wantedStatus))
            throw new IllegalArgumentException("未知合同状态：" + wantedStatus);
        LocalDate effective = date(effectiveOn);
        int from = number(offset, "offset", 0), size = number(limit, "limit", DEFAULT_LIMIT);
        if (from < 0) throw new IllegalArgumentException("offset 必须是非负整数");
        if (size < 1 || size > MAX_LIMIT) throw new IllegalArgumentException("limit 必须在 1 到 " + MAX_LIMIT + " 之间");
        return new ContractSearchQuery(wantedCarrier, wantedContract, wantedStatus, effective, from, size);
    }

    private static String trim(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static LocalDate date(String value) {
        String text = trim(value);
        if (text == null) return null;
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("有效期包含日期必须是 YYYY-MM-DD 日期");
        }
    }

    private static int number(String value, String label, int fallback) {
        String text = trim(value);
        if (text == null) return fallback;
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException(label + " 必须是整数");
        }
    }
}
