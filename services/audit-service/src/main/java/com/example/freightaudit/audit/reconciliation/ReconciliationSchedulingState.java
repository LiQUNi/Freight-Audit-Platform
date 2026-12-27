package com.example.freightaudit.audit.reconciliation;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Last observed scheduling/transport health. Broker outage degrades scheduling, not the core database. */
@Component
public class ReconciliationSchedulingState {
    private volatile boolean degraded;
    private volatile String reason="";
    private volatile Instant changedAt=Instant.now();
    private volatile long queueDepth=-1;
    private volatile double queueAgeSeconds=-1;
    private final String mode;
    private final String role;
    public ReconciliationSchedulingState(@Value("${audit.reconciliation.mode:db}") String mode,
            @Value("${audit.role:all}") String role){
        this.mode=mode;this.role=role;
    }
    public synchronized void ready(){if(degraded||!reason.isEmpty()){degraded=false;reason="";changedAt=Instant.now();}}
    public synchronized void recover(String cause){
        if(degraded&&String.valueOf(cause).equals(reason)){degraded=false;reason="";changedAt=Instant.now();}
    }
    public synchronized void degrade(String cause){
        if(!degraded||!String.valueOf(cause).equals(reason)){degraded=true;reason=cause==null?"UNKNOWN":cause;changedAt=Instant.now();}
    }
    public void queueObserved(long depth,Double ageSeconds){
        this.queueDepth=depth;
        if(ageSeconds!=null)this.queueAgeSeconds=ageSeconds;
    }
    public Map<String,Object> snapshot(){
        var out=new LinkedHashMap<String,Object>();
        out.put("mode",mode);out.put("role",role);out.put("degraded",degraded);
        out.put("reason",reason);out.put("changed_at",changedAt.toString());
        out.put("queue_depth",queueDepth);out.put("queue_age_seconds",queueAgeSeconds);
        return out;
    }
}
