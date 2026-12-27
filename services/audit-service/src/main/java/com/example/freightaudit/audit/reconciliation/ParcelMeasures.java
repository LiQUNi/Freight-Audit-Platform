package com.example.freightaudit.audit.reconciliation;

import java.math.BigDecimal;

/** Canonical units at the parcel boundary. UPS retains its own lb/inch adapter. */
public final class ParcelMeasures {
    private ParcelMeasures() {}
    public record Grams(BigDecimal value) {
        public Grams {positive(value,"重量克");}
    }
    public record Centimeters(BigDecimal value) {
        public Centimeters {positive(value,"尺寸厘米");}
    }
    private static void positive(BigDecimal value,String label) {
        if(value==null||value.signum()<=0)throw new IllegalArgumentException(label+"必须明确填写正数");
    }
}
