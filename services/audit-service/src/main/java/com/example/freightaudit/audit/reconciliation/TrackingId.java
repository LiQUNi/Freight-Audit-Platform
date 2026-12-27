package com.example.freightaudit.audit.reconciliation;

import java.util.Locale;

/** Shared identifier protocol. Raw values remain in immutable source records. */
public record TrackingId(String value) {
    public TrackingId {
        if(value==null)throw new IllegalArgumentException("缺少运单号");
        value=value.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if(!value.matches("[A-Z0-9_-]{1,120}"))throw new IllegalArgumentException("运单号格式错误");
    }
    public static String normalize(String raw) {return new TrackingId(raw).value();}
}
