package com.example.freightaudit.web;

import com.example.freightaudit.security.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** D10: alert inbox actions and business-id tracing. */
@RestController
public class Alerts {
    private final AlertRepository alerts;
    private final TenantAccess access;
    public Alerts(AlertRepository alerts,TenantAccess access){this.alerts=alerts;this.access=access;}

    @GetMapping("/api/alerts")
    Map<String,Object> inbox(@RequestParam(required=false) String state,@RequestParam(defaultValue="50") int limit){
        var tenant=access.current();
        return Map.of("summary",alerts.summary(tenant),"alerts",alerts.list(tenant,state,limit));
    }

    @PostMapping("/api/alerts/{id}/ack")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','REVIEWER','LOGISTICS')")
    Map<String,Object> acknowledge(@PathVariable UUID id){
        var tenant=access.current();
        int changed=alerts.acknowledge(tenant,id);
        if(changed!=1)throw new IllegalArgumentException("只有待处理告警可以确认，请刷新后查看");
        return Map.of("id",id,"state","ACKNOWLEDGED");
    }

    @PostMapping("/api/alerts/{id}/resolve")
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER')")
    Map<String,Object> resolve(@PathVariable UUID id,@RequestParam(required=false) String note){
        var tenant=access.current();
        if(note!=null&&note.length()>300)throw new IllegalArgumentException("处理说明不能超过300字");
        int changed=alerts.resolve(tenant,id,note);
        if(changed!=1)throw new IllegalArgumentException("该告警已恢复，请刷新后查看");
        return Map.of("id",id,"state","RESOLVED");
    }

    @GetMapping("/api/traces")
    Map<String,Object> trace(@RequestParam String business,@RequestParam(defaultValue="50") int limit){
        return alerts.trace(access.current(),business,limit);
    }
}
