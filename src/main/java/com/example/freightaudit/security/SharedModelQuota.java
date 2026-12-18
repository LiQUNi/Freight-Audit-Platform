package com.example.freightaudit.security;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Shared multi-instance model quota backed by one atomic Redis script and a UTC-day control marker. */
@Component
public class SharedModelQuota {
    static final int GLOBAL_LIMIT=150;
    static final int SESSION_LIMIT=5;
    static final int IP_LIMIT=20;
    static final long COOLDOWN_MS=5000;
    static final int TTL_BUFFER_SECONDS=3600;
    private static final long DAY_MS=86_400_000L;
    private static final String UNAVAILABLE="UNAVAILABLE";

    private final SharedQuotaStore store;
    private final JdbcTemplate jdbc;
    private final String mode;
    private final String keySecret;
    private volatile String readiness;

    @Autowired
    public SharedModelQuota(SharedQuotaStore store,JdbcTemplate jdbc,
            @Value("${audit.quota.mode:local}") String mode,
            @Value("${audit.quota.key-secret:}") String keySecret) {
        if(!"local".equals(mode)&&!"shared".equals(mode))
            throw new IllegalArgumentException("audit.quota.mode 仅支持 local 或 shared");
        this.store=store;this.jdbc=jdbc;this.mode=mode;this.keySecret=keySecret;
        this.readiness="local".equals(mode)?"local":"unknown";
        if("shared".equals(mode))checkReady();
    }

    public String mode() {return mode;}

    public String readiness() {
        if(!"shared".equals(mode))return "local";
        if(!"ready".equals(readiness))checkReady();
        return readiness;
    }

    void checkReady() {
        if(!"shared".equals(mode)) {readiness="local";return;}
        if(keySecret==null||keySecret.length()<16) {readiness="misconfigured";return;}
        try {
            store.verifyReady();
            readiness="ready";
        } catch (IllegalStateException misconfigured) {
            readiness="misconfigured";
        } catch (RuntimeException unavailable) {
            readiness="degraded";
        }
    }

    String acquire(String session,String ip) {
        checkReady();
        if(!"ready".equals(readiness))
            return "misconfigured".equals(readiness)?"MISCONFIGURED":UNAVAILABLE;
        try {
            String sessionDigest=digest("session:"+(session==null?"":session));
            String ipDigest=digest("ip:"+(ip==null?"":ip));
            for(int dayAttempt=0;dayAttempt<2;dayAttempt++) {
                long nowMs=store.nowMillis();
                long dayNo=Math.floorDiv(nowMs,DAY_MS);
                LocalDate day=LocalDate.ofEpochDay(dayNo);
                int inserted;
                try {
                    inserted=jdbc.update("insert into audit_quota_day(day,epoch) values(?,?) on conflict (day) do nothing",
                        day,UUID.randomUUID().toString());
                } catch (DataAccessException unavailable) {return UNAVAILABLE;}
                boolean initialize=inserted==1;
                String epoch;
                try {
                    epoch=jdbc.queryForObject("select epoch from audit_quota_day where day=?",String.class,day);
                } catch (DataAccessException unavailable) {return UNAVAILABLE;}
                if(epoch==null||epoch.isBlank())return UNAVAILABLE;
                String result=null;
                int attempts=initialize?1:5;
                for(int i=0;i<attempts;i++) {
                    try {
                        result=store.acquire(dayNo,epoch,initialize,sessionDigest,ipDigest,nowMs);
                    } catch (RuntimeException unavailable) {
                        readiness="degraded";
                        return UNAVAILABLE;
                    }
                    if(!"DATA_LOST".equals(result))break;
                    if(i+1<attempts) {
                        try {Thread.sleep(30);} catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                if("RETRY_DAY".equals(result))continue;
                return result;
            }
            return "RETRY_DAY";
        } catch (RuntimeException unavailable) {
            readiness="degraded";
            return UNAVAILABLE;
        }
    }

    private String digest(String value) {
        try {
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keySecret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            byte[] bytes=mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
            var out=new StringBuilder(bytes.length*2);
            for(byte b:bytes)out.append(String.format("%02x",b));
            return out.toString();
        } catch (java.security.GeneralSecurityException failure) {
            throw new IllegalStateException("配额摘要不可用",failure);
        }
    }
}
