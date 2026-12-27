package com.example.freightaudit.audit.reconciliation;

import com.example.freightaudit.audit.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Durable scheduling intent, independent of the audit_run fencing generation. */
@Repository
public class ReconciliationDispatchRepository {
    private final JdbcTemplate jdbc;
    private final TenantTransactions tx;
    private final TenantAccess access;
    private final ParcelRelationRepository relations;
    public ReconciliationDispatchRepository(JdbcTemplate jdbc,TenantTransactions tx,TenantAccess access,ParcelRelationRepository relations){
        this.jdbc=jdbc;this.tx=tx;this.access=access;this.relations=relations;
    }
    public UUID request(TenantContext tenant,UUID run,String kind){
        return tx.write(tenant,()->{
            access.requireReconciliation(tenant,kind);
            var head=relations.run(tenant,run);
            if(head==null)throw new IllegalArgumentException("批次不存在");
            UUID input=(UUID)head.get("input_revision_id");
            relations.lockInput(tenant,input);
            var locked=relations.lockRun(tenant,run);
            if(jdbc.queryForObject("select count(*) from audit_run where space=? and input_revision_id=? and id<>? and status in ('QUEUED','RUNNING')",Integer.class,tenant.tenant(),input,run)>0)
                throw new ConcurrentModificationException("该输入已有另一复算批次，请待完成或取消后再继续旧批次");
            String status=Objects.toString(locked.get("status"),"");
            if(Set.of("COMPLETED","CANCELLED").contains(status))throw new IllegalArgumentException("该批次已结束，不能继续执行");
            var existing=jdbc.queryForList("select * from reconciliation_dispatch where space=? and run_id=? and state in ('READY','CLAIMED') order by generation desc limit 1 for update",tenant.tenant(),run);
            if("RUNNING".equals(status)&&Boolean.TRUE.equals(locked.get("lease_valid"))){
                if(!existing.isEmpty())return (UUID)existing.getFirst().get("id");
                throw new IllegalStateException("该批次正在由其他执行者处理，请稍后刷新；释放租约后可继续");
            }
            relations.verifyRunInput(tenant,run);
            if(!existing.isEmpty()){
                var previous=existing.getFirst();
                if("CLAIMED".equals(previous.get("state")))throw new IllegalStateException("调度正在处理该任务，请稍后刷新");
                boolean transportDead=jdbc.queryForObject("select exists(select 1 from reconciliation_outbox where space=? and dispatch_id=? and status='DEAD')",Boolean.class,tenant.tenant(),previous.get("id"));
                if(!transportDead&&(!"RESUME".equals(kind)||("RESUME".equals(previous.get("trigger_kind"))&&tenant.actor().equals(previous.get("actor")))))
                    return (UUID)previous.get("id");
                jdbc.update("update reconciliation_dispatch set state='DEAD',last_error_code='SUPERSEDED',updated_at=now() where space=? and id=?",tenant.tenant(),previous.get("id"));
            }
            jdbc.queryForObject("select audit_lock_dispatch_capacity(?)",Object.class,tenant.tenant());
            if(jdbc.queryForObject("select count(*) from reconciliation_dispatch where space=? and state in ('READY','CLAIMED')",Long.class,tenant.tenant())>=1000)
                throw new IllegalStateException("当前工作空间待处理复算过多，请等待已有任务完成后重试");
            UUID id=UUID.randomUUID();
            jdbc.update("""
                insert into reconciliation_dispatch(space,id,run_id,generation,actor,organization_role,trigger_kind)
                select ?,?,?,coalesce(max(generation),0)+1,?,?,? from reconciliation_dispatch where space=? and run_id=?
                """,tenant.tenant(),id,run,tenant.actor(),tenant.organizationRole(),kind,tenant.tenant(),run);
            jdbc.update("update audit_run set status='QUEUED',lease_owner=null,lease_expires_at=null,error=null,finished_at=null where space=? and id=?",tenant.tenant(),run);
            relations.event(tenant,"RECONCILIATION_DISPATCH_REQUESTED",run.toString(),Map.of("dispatch",id.toString(),"kind",kind));
            return id;
        });
    }
    public Map<String,Object> claim(String owner){
        var rows=jdbc.queryForList("select * from audit_claim_reconciliation_dispatch(?)",owner);
        return rows.isEmpty()?null:rows.getFirst();
    }
    public Map<String,Object> claimed(String space,UUID id,String owner){
        return tx.recovery(space,()->{
            var rows=jdbc.queryForList("""
                select d.*,r.input_revision_id from reconciliation_dispatch d join audit_run r
                 on r.space=d.space and r.id=d.run_id
                where d.space=? and d.id=? and d.state='CLAIMED' and d.claim_owner=?
                 and d.claim_until>clock_timestamp()
                """,space,id,owner);
            return rows.isEmpty()?null:rows.getFirst();
        });
    }
    public String finish(String space,UUID id,String owner,boolean transientFailure){
        return finish(space,id,owner,transientFailure,"EXECUTION_REJECTED","复算调度失败或权限已失效，请检查后手工继续");
    }
    public String finish(String space,UUID id,String owner,boolean transientFailure,String failureCode,String diagnostic){
        return tx.recovery(space,()->{
            var targets=jdbc.queryForList("""
                select r.id,r.input_revision_id from reconciliation_dispatch d join audit_run r on r.space=d.space and r.id=d.run_id
                where d.space=? and d.id=? and d.state='CLAIMED' and d.claim_owner=?
                """,space,id,owner);
            if(targets.isEmpty())return null;
            var targetRun=targets.getFirst();
            if(targetRun.get("input_revision_id")!=null)jdbc.queryForList("select id from parcel_input_revision where space=? and id=? for update",space,targetRun.get("input_revision_id"));
            jdbc.queryForList("select id from audit_run where space=? and id=? for update",space,targetRun.get("id"));
            var rows=jdbc.queryForList("select * from reconciliation_dispatch where space=? and id=? and state='CLAIMED' and claim_owner=? for update",space,id,owner);
            if(rows.isEmpty())return null;
            var dispatch=rows.getFirst();
            UUID run=(UUID)dispatch.get("run_id");
            var state=jdbc.queryForMap("select status,input_revision_id,lease_expires_at>clock_timestamp() as live from audit_run where space=? and id=?",space,run);
            if("RUNNING".equals(state.get("status"))&&Boolean.TRUE.equals(state.get("live")))return null;
            boolean done=Set.of("COMPLETED","CANCELLED").contains(state.get("status"));
            boolean retry=!done&&transientFailure&&((Number)dispatch.get("attempts")).intValue()<3;
            String target=done?"DONE":retry?"READY":"DEAD";
            jdbc.update("""
                update reconciliation_dispatch set state=?,claim_owner=null,claim_until=null,
                 available_at=clock_timestamp()+interval '5 seconds',updated_at=now(),last_error_code=?
                where space=? and id=? and state='CLAIMED' and claim_owner=?
                """,target,done?null:retry?"TRANSIENT_FAILURE":failureCode,space,id,owner);
            if(retry)jdbc.update("update audit_run set status='QUEUED',lease_owner=null,lease_expires_at=null where space=? and id=? and status not in ('COMPLETED','CANCELLED') and (status<>'RUNNING' or lease_expires_at<=clock_timestamp())",space,run);
            if(!done&&!retry)jdbc.update("""
                update audit_run set status='FAILED',error=coalesce(error,?),
                 finished_at=now(),lease_owner=null,lease_expires_at=null
                where space=? and id=? and status not in ('COMPLETED','CANCELLED')
                 and (status<>'RUNNING' or lease_expires_at<=clock_timestamp())
                """,diagnostic,space,run);
            if(!done&&!retry)jdbc.update("""
                insert into audit_alert(space,business_type,business_id,code,severity,message,detail)
                values(?,'RECONCILIATION',?,'RUN_DISPATCH_FAILED','WARNING','复算调度未完成，请检查任务详情后重试',?::jsonb)
                on conflict(space,business_type,business_id,code) where state<>'RESOLVED'
                do update set occurrences=audit_alert.occurrences+1,last_seen_at=now(),detail=excluded.detail
                """,space,Objects.toString(state.get("input_revision_id"),run.toString()),com.example.freightaudit.audit.Json.write(Map.of("run",run.toString(),"dispatch",id.toString())));
            jdbc.update("insert into audit_event(space,actor,action,resource_id,detail) values(?,'system','RECONCILIATION_DISPATCH_FINISHED',?,?::jsonb)",
                space,run.toString(),com.example.freightaudit.audit.Json.write(Map.of("dispatch",id.toString(),"state",target)));
            return target;
        });
    }
}
