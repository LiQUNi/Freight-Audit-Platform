package com.example.freightaudit.dispute;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;

/** Validated filters for {@code GET /api/cases/search}; unknown tenants/spaces can never be supplied. */
public record CaseSearchQuery(String status, String source, String tracking, String title, LocalDate updatedFrom,
        LocalDate updatedTo, int offset, int limit) {
    public static final int MAX_LIMIT = 200;
    public static final int DEFAULT_LIMIT = 25;
    /** Same set as the V19 status check; the legacy DISPUTE_SENT label stays display-only. */
    public static final Set<String> STATUSES = Set.of("PENDING_REVIEW", "DISPUTE_SENT", "DRAFT", "RETURNED",
            "APPROVED", "REGISTERED", "IN_PROGRESS", "CLOSED", "CANCELLED");
    public static final Set<String> SOURCES = Set.of("LEGACY", "RELATION");

    public static CaseSearchQuery parse(String status, String source, String tracking, String q, String updatedFrom,
            String updatedTo, String offset, String limit) {
        String wantedStatus = trim(status), wantedSource = trim(source);
        if (wantedStatus != null && !STATUSES.contains(wantedStatus))
            throw new IllegalArgumentException("未知案件状态：" + wantedStatus);
        if (wantedSource != null && !SOURCES.contains(wantedSource))
            throw new IllegalArgumentException("未知案件来源：" + wantedSource);
        String trackingLike = like(trim(tracking), "运单号");
        String titleLike = like(trim(q), "案件名称");
        LocalDate from = date(updatedFrom, "更新时间起"), to = date(updatedTo, "更新时间止");
        if (from != null && to != null && from.isAfter(to))
            throw new IllegalArgumentException("更新时间起不能晚于更新时间止");
        int from0 = number(offset, "offset", 0), size = number(limit, "limit", DEFAULT_LIMIT);
        if (from0 < 0) throw new IllegalArgumentException("offset 必须是非负整数");
        if (size < 1 || size > MAX_LIMIT) throw new IllegalArgumentException("limit 必须在 1 到 " + MAX_LIMIT + " 之间");
        return new CaseSearchQuery(wantedStatus, wantedSource, trackingLike, titleLike, from, to, from0, size);
    }

    private static String trim(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Literal contains: user '%', '_' and '\' are escaped, SQL adds ESCAPE '\'. */
    private static String like(String value, String label) {
        if (value == null) return null;
        if (value.length() > 120) throw new IllegalArgumentException(label + "最多 120 个字符");
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static LocalDate date(String value, String label) {
        String text = trim(value);
        if (text == null) return null;
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException(label + "必须是 YYYY-MM-DD 日期");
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
