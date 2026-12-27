package com.example.freightaudit.audit.security;

import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Controllable failure injection for real process-kill/pause acceptance. Production default is
 * empty (all points off); points are matched by exact comma-separated name. No business rule changes.
 */
@Component
public class AuditFailpoint {
    private static final Logger log=LoggerFactory.getLogger(AuditFailpoint.class);
    public static final AuditFailpoint NONE=new AuditFailpoint("",0);
    private final Set<String> points;
    private final long holdMs;
    public AuditFailpoint(@Value("${audit.failpoint:}") String configured,
            @Value("${audit.failpoint-hold-ms:0}") long holdMs){
        var set=new HashSet<String>();
        if(configured!=null)for(String item:configured.split(","))if(!item.isBlank())set.add(item.trim().toUpperCase(Locale.ROOT));
        this.points=Set.copyOf(set);this.holdMs=Math.max(0,holdMs);
    }
    public boolean active(String name){return points.contains(name.toUpperCase(Locale.ROOT));}
    /** Terminates this process immediately (simulating a crash) without any cleanup transaction. */
    public void halt(String name){
        if(!active(name))return;
        log.warn("AUDIT_FAILPOINT halt point={}",name);
        System.out.flush();System.err.flush();
        Runtime.getRuntime().halt(137);
    }
    /** Pauses the calling execution thread for the configured hold duration; used for lease/cancel races. */
    public void hold(String name){
        if(!active(name)||holdMs<=0)return;
        log.info("AUDIT_FAILPOINT hold point={} ms={}",name,holdMs);
        try{Thread.sleep(holdMs);}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
    }
    public void hold(String name,long millis){
        if(!active(name)||millis<=0)return;
        try{Thread.sleep(millis);}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
    }
}
