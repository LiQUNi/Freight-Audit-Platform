package com.example.freightaudit.audit.security;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper;
import com.example.freightaudit.audit.security.mapper.AlertQueryMapper;
import com.example.freightaudit.audit.security.mapper.AlertWriteMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * D10: durable business alerts and business-id tracing.
 * Raising the same open failure again increments its occurrence count; a successful
 * recovery resolves the open alerts of that business object instead of hiding them.
 */
@Service
public class AlertRepository {
    private final MeterRegistry meter;
    private final AlertQueryMapper queries;
    private final AlertWriteMapper alerts;
    private final AuditEventMapper events;
    public AlertRepository(MeterRegistry meter,AlertQueryMapper queries,AlertWriteMapper alerts,AuditEventMapper events){
        this.meter=meter;this.queries=queries;this.alerts=alerts;this.events=events;
    }

    public UUID raise(TenantContext tenant,String type,String businessId,String code,String severity,String message,
            Object detail){
        String cleanType=type.length()>40?type.substring(0,40):type;
        String cleanCode=code.length()>80?code.substring(0,80):code;
        String cleanMessage=message.length()>1000?message.substring(0,1000):message;
        alerts.raise(UUID.randomUUID(),tenant.tenant(),cleanType,businessId,cleanCode,severity,cleanMessage,Json.write(detail));
        UUID id=alerts.openId(tenant.tenant(),cleanType,businessId,cleanCode);
        events.insert(tenant.tenant(),tenant.actor(),"ALERT_RAISED",businessId,Json.write(Map.of("alert",id.toString(),
            "code",cleanCode,"severity",severity,"message",cleanMessage)));
        if(meter!=null)meter.counter("audit.business.alerts","type",cleanType,"code",cleanCode,"severity",severity).increment();
        return id;
    }
    /** A successful retry resolves the open alerts of the same business object. */
    public int resolveByBusiness(TenantContext tenant,String businessId,String codePrefix){
        var ids=alerts.openIdsByPrefix(tenant.tenant(),businessId,codePrefix+"%");
        int changed=0;
        for(UUID id:ids){
            changed+=alerts.resolveOne(tenant.tenant(),id,tenant.actor());
            event(tenant,"ALERT_RESOLVED",businessId,Map.of("alert",id.toString(),"by","system-recovery"));
        }
        return changed;
    }
    public int acknowledge(TenantContext tenant,UUID id){
        int changed=alerts.acknowledge(tenant.tenant(),id,tenant.actor());
        if(changed==1)event(tenant,"ALERT_ACKNOWLEDGED",businessOf(tenant,id),Map.of("alert",id.toString()));
        return changed;
    }
    public int resolve(TenantContext tenant,UUID id,String note){
        int changed=alerts.resolve(tenant.tenant(),id,tenant.actor(),
            Json.write(Map.of("resolution",note==null?"":note)));
        if(changed==1)event(tenant,"ALERT_RESOLVED",businessOf(tenant,id),Map.of("alert",id.toString(),
            "note",note==null?"":note));
        return changed;
    }
    public List<Map<String,Object>> list(TenantContext tenant,String state,int limit){
        String filterState=state==null||state.isBlank()?null:state;
        return queries.list(tenant.tenant(),filterState,Math.min(Math.max(limit,1),200));
    }
    public Map<String,Object> summary(TenantContext tenant){
        return queries.summary(tenant.tenant());
    }
    /** Events and alerts that point at one business id, newest first. */
    public Map<String,Object> trace(TenantContext tenant,String businessId,int limit){
        String id=businessId==null?"":businessId.trim();
        if(id.isEmpty()||id.length()>80)throw new IllegalArgumentException("请输入80字以内的业务编号");
        int size=Math.min(Math.max(limit,1),200);
        var events=queries.traceEvents(tenant.tenant(),id,"%"+id+"%",size);
        var alerts=queries.traceAlerts(tenant.tenant(),id,size);
        return Map.of("business",id,"events",events,"alerts",alerts);
    }
    private String businessOf(TenantContext tenant,UUID id){
        String business=alerts.businessId(tenant.tenant(),id);
        return business==null?"":business;
    }
    private void event(TenantContext tenant,String action,String resource,Object detail){
        events.insert(tenant.tenant(),tenant.actor(),action,resource,Json.write(detail));
    }
}
