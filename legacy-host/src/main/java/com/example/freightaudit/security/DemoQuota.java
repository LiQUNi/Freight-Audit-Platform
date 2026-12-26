package com.example.freightaudit.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DemoQuota {
    private final Clock clock;
    private final String mode;
    private final SharedModelQuota shared;
    private final MeterRegistry metrics;
    private final Map<String,Counter> counters=new ConcurrentHashMap<>();
    private LocalDate day;
    private int total;
    private final Map<String,Integer> sessions=new HashMap<>(),ips=new HashMap<>();
    private final Map<String,Instant> last=new HashMap<>();

    public DemoQuota(Clock clock) {this(clock,"local",null,null);}

    @Autowired
    public DemoQuota(Clock clock,@Value("${audit.quota.mode:local}") String mode,SharedModelQuota shared,
            ObjectProvider<MeterRegistry> metrics) {
        if(!"local".equals(mode)&&!"shared".equals(mode))
            throw new IllegalArgumentException("audit.quota.mode 仅支持 local 或 shared");
        if("shared".equals(mode)&&shared==null)throw new IllegalStateException("共享模型配额缺少实现");
        this.clock=clock;this.mode=mode;this.shared=shared;this.metrics=metrics==null?null:metrics.getIfAvailable();
    }

    public String mode() {return mode;}

    public String healthStatus() {return "local".equals(mode)?"local":shared.readiness();}

    public void acquire(String session,String ip) {
        if("shared".equals(mode)) {
            String status=shared.acquire(session,ip);
            if("ALLOWED".equals(status)) {
                record("shared","allowed","ALLOWED");
                return;
            }
            record("shared","rejected",status);
            if("GLOBAL_LIMIT".equals(status)||"SESSION_LIMIT".equals(status)||"IP_LIMIT".equals(status))
                throw new IllegalArgumentException("今日模型额度已用完");
            if("COOLDOWN".equals(status))throw new IllegalArgumentException("请间隔5秒后再调用");
            throw new IllegalArgumentException("模型配额服务暂不可用，请稍后重试或人工录入");
        }
        String reason;
        synchronized(this) {
            LocalDate today=LocalDate.now(clock.withZone(ZoneOffset.UTC));
            if(!today.equals(day)) {day=today;total=0;sessions.clear();ips.clear();last.clear();}
            if(total>=150)reason="GLOBAL_LIMIT";
            else if(sessions.getOrDefault(session,0)>=5)reason="SESSION_LIMIT";
            else if(ips.getOrDefault(ip,0)>=20)reason="IP_LIMIT";
            else if(last.containsKey(session)&&Duration.between(last.get(session),clock.instant()).getSeconds()<5)reason="COOLDOWN";
            else {
                total++;sessions.merge(session,1,Integer::sum);ips.merge(ip,1,Integer::sum);last.put(session,clock.instant());
                reason="ALLOWED";
            }
        }
        record("local","ALLOWED".equals(reason)?"allowed":"rejected",reason);
        if("GLOBAL_LIMIT".equals(reason)||"SESSION_LIMIT".equals(reason)||"IP_LIMIT".equals(reason))
            throw new IllegalArgumentException("今日模型额度已用完");
        if("COOLDOWN".equals(reason))throw new IllegalArgumentException("请间隔5秒后再调用");
    }

    private void record(String quotaMode,String outcome,String reason) {
        if(metrics==null)return;
        counters.computeIfAbsent(quotaMode+"|"+outcome+"|"+reason,key->Counter.builder("audit.quota.calls")
            .description("Model quota acquisition outcomes")
            .tags("mode",quotaMode,"outcome",outcome,"reason",reason).register(metrics)).increment();
    }
}
