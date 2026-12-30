package com.example.freightaudit.audit.reconciliation;

import com.example.freightaudit.audit.security.*;
import java.util.*;
import org.springframework.stereotype.Repository;

/** Durable scheduling intent, independent of the audit_run fencing generation. */
@Repository
public class ReconciliationDispatchRepository {
    private final TenantTransactions tx;
    private final TenantAccess access;
    private final ParcelRelationRepository relations;
    private final com.example.freightaudit.audit.reconciliation.mapper.DispatchMapper dispatches;
    private final com.example.freightaudit.audit.reconciliation.mapper.RunMapper runs;
    private final com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper events;
    public ReconciliationDispatchRepository(TenantTransactions tx,TenantAccess access,ParcelRelationRepository relations,
            com.example.freightaudit.audit.reconciliation.mapper.DispatchMapper dispatches,
            com.example.freightaudit.audit.reconciliation.mapper.RunMapper runs,
            com.example.freightaudit.audit.ingestion.mapper.AuditEventMapper events){
        this.tx=tx;this.access=access;this.relations=relations;this.dispatches=dispatches;this.runs=runs;
        this.events=events;
    }
    public UUID request(TenantContext tenant,UUID run,String kind){
        return tx.write(tenant,()->{
            access.requireReconciliation(tenant,kind);
            var head=relations.run(tenant,run);
            if(head==null)throw new IllegalArgumentException("批次不存在");
            UUID input=(UUID)head.get("input_revision_id");
            relations.lockInput(tenant,input);
            var locked=relations.lockRun(tenant,run);
            if(runs.conflictingActiveRuns(tenant.tenant(),input,run)>0)
                throw new ConcurrentModificationException("该输入已有另一复算批次，请待完成或取消后再继续旧批次");
            String status=Objects.toString(locked.get("status"),"");
            if(Set.of("COMPLETED","CANCELLED").contains(status))throw new IllegalArgumentException("该批次已结束，不能继续执行");
            var existing=dispatches.existing(tenant.tenant(),run);
            if("RUNNING".equals(status)&&Boolean.TRUE.equals(locked.get("lease_valid"))){
                if(!existing.isEmpty())return (UUID)existing.getFirst().get("id");
                throw new IllegalStateException("该批次正在由其他执行者处理，请稍后刷新；释放租约后可继续");
            }
            relations.verifyRunInput(tenant,run);
            if(!existing.isEmpty()){
                var previous=existing.getFirst();
                if("CLAIMED".equals(previous.get("state")))throw new IllegalStateException("调度正在处理该任务，请稍后刷新");
                boolean transportDead=Boolean.TRUE.equals(dispatches.transportDead(tenant.tenant(),previous.get("id")));
                if(!transportDead&&(!"RESUME".equals(kind)||("RESUME".equals(previous.get("trigger_kind"))&&tenant.actor().equals(previous.get("actor")))))
                    return (UUID)previous.get("id");
                dispatches.supersede(tenant.tenant(),previous.get("id"));
            }
            dispatches.lockCapacity(tenant.tenant());
            if(dispatches.readyCount(tenant.tenant())>=1000)
                throw new IllegalStateException("当前工作空间待处理复算过多，请等待已有任务完成后重试");
            UUID id=UUID.randomUUID();
            dispatches.insertDispatch(tenant.tenant(),id,run,tenant.actor(),tenant.organizationRole(),kind);
            dispatches.queueRun(tenant.tenant(),run);
            relations.event(tenant,"RECONCILIATION_DISPATCH_REQUESTED",run.toString(),Map.of("dispatch",id.toString(),"kind",kind));
            return id;
        });
    }
    public Map<String,Object> claim(String owner){
        return dispatches.claim(owner);
    }
    /**
     * 任务终态的真实数据库时间（只读，事务外调用）：仅当 finished_at 非空返回 duration_ms。
     * 用于把任务端到端耗时与单次执行尝试耗时区分开，不参与任何业务写入。
     */
    public Map<String,Object> runOutcome(String space,UUID run){
        return tx.recovery(space,()->dispatches.runOutcome(space,run));
    }
    public Map<String,Object> claimed(String space,UUID id,String owner){
        return tx.recovery(space,()->dispatches.claimed(space,id,owner));
    }
    public String finish(String space,UUID id,String owner,boolean transientFailure){
        return finish(space,id,owner,transientFailure,"EXECUTION_REJECTED","复算调度失败或权限已失效，请检查后手工继续");
    }
    public String finish(String space,UUID id,String owner,boolean transientFailure,String failureCode,String diagnostic){
        return tx.recovery(space,()->{
            var targets=dispatches.targets(space,id,owner);
            if(targets.isEmpty())return null;
            var targetRun=targets.getFirst();
            if(targetRun.get("input_revision_id")!=null)dispatches.lockInputRevision(space,(UUID)targetRun.get("input_revision_id"));
            dispatches.lockRunRow(space,(UUID)targetRun.get("id"));
            var dispatch=dispatches.lockClaimed(space,id,owner);
            if(dispatch==null)return null;
            UUID run=(UUID)dispatch.get("run_id");
            var state=dispatches.runState(space,run);
            if("RUNNING".equals(state.get("status"))&&Boolean.TRUE.equals(state.get("live")))return null;
            boolean done=Set.of("COMPLETED","CANCELLED").contains(state.get("status"));
            boolean retry=!done&&transientFailure&&((Number)dispatch.get("attempts")).intValue()<3;
            String target=done?"DONE":retry?"READY":"DEAD";
            dispatches.markDispatch(space,id,owner,target,done?null:retry?"TRANSIENT_FAILURE":failureCode);
            if(retry)dispatches.retryRun(space,run);
            if(!done&&!retry)dispatches.failRun(space,run,diagnostic);
            if(!done&&!retry)dispatches.raiseRunAlert(space,Objects.toString(state.get("input_revision_id"),run.toString()),
                com.example.freightaudit.audit.Json.write(Map.of("run",run.toString(),"dispatch",id.toString())));
            events.insert(space,"system","RECONCILIATION_DISPATCH_FINISHED",run.toString(),
                com.example.freightaudit.audit.Json.write(Map.of("dispatch",id.toString(),"state",target)));
            return target;
        });
    }
}
