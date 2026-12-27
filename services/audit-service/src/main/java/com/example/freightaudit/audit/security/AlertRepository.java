package com.example.freightaudit.audit.security;

import com.example.freightaudit.audit.Json;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * D10: durable business alerts and business-id tracing.
 * Raising the same open failure again increments its occurrence count; a successful
 * recovery resolves the open alerts of that business object instead of hiding them.
 */
@Service
public class AlertRepository {
    private final JdbcTemplate jdbc;
    private final MeterRegistry meter;
    public AlertRepository(JdbcTemplate jdbc,MeterRegistry meter){this.jdbc=jdbc;this.meter=meter;}

    public UUID raise(TenantContext tenant,String type,String businessId,String code,String severity,String message,
            Object detail){
        String cleanType=type.length()>40?type.substring(0,40):type;
        String cleanCode=code.length()>80?code.substring(0,80):code;
        String cleanMessage=message.length()>1000?message.substring(0,1000):message;
        jdbc.update("""
            insert into audit_alert(id,space,business_type,business_id,code,severity,message,detail)
            values(?,?,?,?,?,?,?,?::jsonb)
            on conflict (space,business_type,business_id,code) where state<>'RESOLVED'
            do update set occurrences=audit_alert.occurrences+1,last_seen_at=now(),severity=excluded.severity,
             message=excluded.message,detail=excluded.detail
            """,UUID.randomUUID(),tenant.tenant(),cleanType,businessId,cleanCode,severity,cleanMessage,Json.write(detail));
        UUID id=jdbc.queryForObject("""
            select id from audit_alert where space=? and business_type=? and business_id=? and code=? and state<>'RESOLVED'
            """,UUID.class,tenant.tenant(),cleanType,businessId,cleanCode);
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),"ALERT_RAISED",businessId,Json.write(Map.of("alert",id.toString(),"code",cleanCode,
                "severity",severity,"message",cleanMessage)),tenant.tenant());
        if(meter!=null)meter.counter("audit.business.alerts","type",cleanType,"code",cleanCode,"severity",severity).increment();
        return id;
    }
    /** A successful retry resolves the open alerts of the same business object. */
    public int resolveByBusiness(TenantContext tenant,String businessId,String codePrefix){
        var ids=jdbc.queryForList("""
            select id from audit_alert where space=? and business_id=? and state<>'RESOLVED' and code like ?
            """,UUID.class,tenant.tenant(),businessId,codePrefix+"%");
        int changed=0;
        for(UUID id:ids){
            changed+=jdbc.update("""
                update audit_alert set state='RESOLVED',resolved_by=?,resolved_at=now()
                where space=? and id=? and state<>'RESOLVED'
                """,tenant.actor(),tenant.tenant(),id);
            event(tenant,"ALERT_RESOLVED",businessId,Map.of("alert",id.toString(),"by","system-recovery"));
        }
        return changed;
    }
    public int acknowledge(TenantContext tenant,UUID id){
        int changed=jdbc.update("""
            update audit_alert set state='ACKNOWLEDGED',acknowledged_by=?,acknowledged_at=now()
            where space=? and id=? and state='OPEN'
            """,tenant.actor(),tenant.tenant(),id);
        if(changed==1)event(tenant,"ALERT_ACKNOWLEDGED",businessOf(tenant,id),Map.of("alert",id.toString()));
        return changed;
    }
    public int resolve(TenantContext tenant,UUID id,String note){
        int changed=jdbc.update("""
            update audit_alert set state='RESOLVED',resolved_by=?,resolved_at=now(),
             detail=detail||?::jsonb
            where space=? and id=? and state<>'RESOLVED'
            """,tenant.actor(),Json.write(Map.of("resolution",note==null?"":note)),tenant.tenant(),id);
        if(changed==1)event(tenant,"ALERT_RESOLVED",businessOf(tenant,id),Map.of("alert",id.toString(),
            "note",note==null?"":note));
        return changed;
    }
    public List<Map<String,Object>> list(TenantContext tenant,String state,int limit){
        String filter=state==null||state.isBlank()?"":" and state=?";
        var args=new ArrayList<Object>();args.add(tenant.tenant());
        if(!filter.isEmpty())args.add(state);
        args.add(Math.min(Math.max(limit,1),200));
        return jdbc.queryForList("""
            select id,business_type,business_id,code,severity,message,state,occurrences,detail,
             first_seen_at,last_seen_at,acknowledged_by,acknowledged_at,resolved_by,resolved_at
            from audit_alert where space=?"""+filter+"""
             order by case state when 'OPEN' then 0 when 'ACKNOWLEDGED' then 1 else 2 end,last_seen_at desc limit ?
            """,args.toArray());
    }
    public Map<String,Object> summary(TenantContext tenant){
        return jdbc.queryForMap("""
            select count(*) filter(where state='OPEN') as open,
             count(*) filter(where state='ACKNOWLEDGED') as acknowledged,
             count(*) filter(where state='RESOLVED') as resolved
            from audit_alert where space=?
            """,tenant.tenant());
    }
    /** Events and alerts that point at one business id, newest first. */
    public Map<String,Object> trace(TenantContext tenant,String businessId,int limit){
        String id=businessId==null?"":businessId.trim();
        if(id.isEmpty()||id.length()>80)throw new IllegalArgumentException("请输入80字以内的业务编号");
        int size=Math.min(Math.max(limit,1),200);
        var events=jdbc.queryForList("""
            select created_at,actor,action,resource_id,detail from audit_event
            where space=? and (resource_id=? or detail::text like ?)
            order by created_at desc limit ?
            """,tenant.tenant(),id,"%"+id+"%",size);
        var alerts=jdbc.queryForList("""
            select id,business_type,business_id,code,severity,message,state,occurrences,last_seen_at
            from audit_alert where space=? and business_id=? order by last_seen_at desc limit ?
            """,tenant.tenant(),id,size);
        return Map.of("business",id,"events",events,"alerts",alerts);
    }
    private String businessOf(TenantContext tenant,UUID id){
        var rows=jdbc.queryForList("select business_id from audit_alert where space=? and id=?",tenant.tenant(),id);
        return rows.isEmpty()?"":String.valueOf(rows.getFirst().get("business_id"));
    }
    private void event(TenantContext tenant,String action,String resource,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,resource,Json.write(detail),tenant.tenant());
    }
}
