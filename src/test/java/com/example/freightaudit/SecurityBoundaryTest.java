package com.example.freightaudit;

import static org.junit.jupiter.api.Assertions.*;
import com.example.freightaudit.security.DemoQuota;
import com.example.freightaudit.web.AuditController;
import java.time.*;
import org.junit.jupiter.api.Test;

class SecurityBoundaryTest {
    static class TestClock extends Clock {
        Instant now=Instant.parse("2026-02-01T00:00:00Z");
        public ZoneId getZone() {return ZoneOffset.UTC;}
        public Clock withZone(ZoneId zone) {return this;}
        public Instant instant() {return now;}
        void advance(long seconds) {now=now.plusSeconds(seconds);}
    }
    @Test void quotaHasCooldownSessionIpGlobalAndUtcReset() {
        var clock=new TestClock();var quota=new DemoQuota(clock);
        quota.acquire("a","ip-a");
        assertThrows(IllegalArgumentException.class,()->quota.acquire("a","ip-a"));
        for(int i=0;i<4;i++) {clock.advance(5);quota.acquire("a","ip-a");}
        clock.advance(5);assertThrows(IllegalArgumentException.class,()->quota.acquire("a","ip-a"));
        for(int i=0;i<15;i++) quota.acquire("ip-session"+i,"ip-a");
        assertThrows(IllegalArgumentException.class,()->quota.acquire("another-session","ip-a"));
        for(int i=0;i<130;i++) quota.acquire("global-session"+i,"global-ip"+i);
        assertThrows(IllegalArgumentException.class,()->quota.acquire("last","last-ip"));
        clock.advance(86400);assertDoesNotThrow(()->quota.acquire("a","ip-a"));
    }
    @Test void spreadsheetFormulaPayloadsAreEscaped() {
        for(String payload:new String[]{"=HYPERLINK(\"https://example.test\")","+SUM(1,2)","@SUM(1)","-2+3","\t=1","=cmd\nsecond line"})
            assertTrue(AuditController.safe(payload).startsWith("'"));
        assertEquals("1Z999001",AuditController.safe("1Z999001"));
    }
}
