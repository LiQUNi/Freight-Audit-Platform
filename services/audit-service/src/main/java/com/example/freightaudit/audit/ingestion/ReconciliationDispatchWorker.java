package com.example.freightaudit.audit.ingestion;

import com.example.freightaudit.audit.reconciliation.ReconciliationDispatchRepository;
import com.example.freightaudit.audit.reconciliation.ReconciliationMetrics;
import com.example.freightaudit.audit.reconciliation.ReconciliationSchedulingState;
import com.example.freightaudit.audit.security.AuditRole;
import com.example.freightaudit.audit.security.TenantAccess;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** DB dispatch mode: durable occupancy is allocated by PostgreSQL, not by this pool. */
@Component
public class ReconciliationDispatchWorker {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(ReconciliationDispatchWorker.class);
    private final ReconciliationDispatchRepository dispatch;
    private final ParcelRelationImportService importer;
    private final TenantAccess access;
    private final ReconciliationMetrics metrics;
    private final ReconciliationSchedulingState state;
    private final boolean enabled;
    private final String mode;
    private final String owner=UUID.randomUUID().toString();
    private final AtomicInteger active=new AtomicInteger();
    private final ExecutorService pool=new ThreadPoolExecutor(2,2,0L,TimeUnit.MILLISECONDS,
        new SynchronousQueue<>(),new ThreadPoolExecutor.AbortPolicy());
    public ReconciliationDispatchWorker(ReconciliationDispatchRepository dispatch,ParcelRelationImportService importer,TenantAccess access,
            boolean enabled,boolean bootstrap){this(dispatch,importer,access,enabled,bootstrap,"db",null,null,"all");}
    @org.springframework.beans.factory.annotation.Autowired
    public ReconciliationDispatchWorker(ReconciliationDispatchRepository dispatch,ParcelRelationImportService importer,TenantAccess access,
            @Value("${audit.reconciliation.dispatch-enabled:true}") boolean enabled,
            @Value("${audit.bootstrap-only:false}") boolean bootstrap,
            @Value("${audit.reconciliation.mode:db}") String mode,
            ReconciliationMetrics metrics,ReconciliationSchedulingState state,
            @Value("${audit.role:all}") String role){
        if(!Set.of("db","rabbit").contains(mode))throw new IllegalArgumentException("复算调度模式必须为db或rabbit");
        this.dispatch=dispatch;this.importer=importer;this.access=access;
        this.enabled=enabled&&!bootstrap&&AuditRole.runsReconciliationExecution(role);
        this.mode=mode;this.metrics=metrics;this.state=state;
    }
    public boolean isExecutionEnabled(){return enabled&&"db".equals(mode);}
    @Scheduled(fixedDelayString="${audit.reconciliation.poll-ms:1000}")
    public void poll(){
        if(!enabled||!"db".equals(mode))return;
        try{
            while(active.get()<2){
                var claim=dispatch.claim(owner);
                if(claim==null)return;
                String space=claim.get("space").toString();UUID id=(UUID)claim.get("id");
                active.incrementAndGet();
                try{pool.submit(()->execute(space,id));}
                catch(RejectedExecutionException stopped){active.decrementAndGet();dispatch.finish(space,id,owner,true);return;}
            }
        }catch(org.springframework.dao.DataAccessException unavailable){
            if(state!=null)state.degrade("DATABASE_UNAVAILABLE");
            log.warn("数据库复算调度暂不可用：{}",unavailable.getClass().getSimpleName());
        }
    }
    private void execute(String space,UUID id){
        try{executeClaim(space,id,owner);}
        catch(org.springframework.dao.DataAccessException unavailable){log.warn("复算调度结果待恢复 dispatch={}",id);}
        finally{active.decrementAndGet();}
    }
    /** Synchronous handoff: caller ACKs only after this durable finish returns. */
    public void executeClaim(String space,UUID id,String claimOwner){
        boolean temporary=false,lostFencing=false;
        String code="EXECUTION_REJECTED",diagnostic="复算执行未完成，请查看任务诊断后重试";
        var row=dispatch.claimed(space,id,claimOwner);
        if(row==null)return;
        UUID runId=(UUID)row.get("run_id");
        long started=System.nanoTime();
        if(metrics!=null)metrics.dispatchClaimed(space,id);
        String outcome=null;
        try{
            var tenant=access.worker(space,(String)row.get("actor"),(String)row.get("organization_role"));
            importer.executeRun(tenant,(UUID)row.get("input_revision_id"),(UUID)row.get("run_id"),(String)row.get("trigger_kind"));
        }catch(ParcelRelationImportService.ExecutionLostException lost){
            lostFencing=true;
            log.info("复算执行权已失效，交由恢复链处理 dispatch={}",id);
        }catch(org.springframework.dao.DataAccessException databaseFailure){
            temporary=retryable(databaseFailure);code="DATABASE_FAILURE";diagnostic="数据库执行失败，请检查任务后重试";
            if(state!=null)state.degrade("DATABASE_UNAVAILABLE");
        }catch(com.example.freightaudit.audit.security.AccessDeniedException revoked){code="AUTH_REVOKED";diagnostic="请求账号或工作空间权限已失效，请恢复授权后手工继续或重新复算";}
        catch(IllegalArgumentException rejected){code="INPUT_REJECTED";diagnostic=Objects.toString(rejected.getMessage(),"输入不符合复算要求，请重新复算");if(diagnostic.length()>500)diagnostic=diagnostic.substring(0,500);}
        catch(RuntimeException rejected){
            temporary=retryable(rejected);
            if(temporary){code="DATABASE_FAILURE";diagnostic="数据库执行暂时失败，等待有限重试";}
            log.warn("复算调度未完成 dispatch={} cause={}",id,rejected.getClass().getSimpleName());
        }
        finally{
            try{outcome=lostFencing?"LOST":dispatch.finish(space,id,claimOwner,temporary,code,diagnostic);}
            finally{
                if(metrics!=null){metrics.dispatchFinished(space,id,outcome==null?"LOST":outcome);
                    metrics.runDuration(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
                    if(!"LOST".equals(outcome))recordTaskDuration(space,runId);}
                com.example.freightaudit.audit.security.IdentityContext.clear();
            }
        }
    }
    /**
     * 任务端到端耗时只取数据库真实时间（created_at → finished_at），每个终态任务记录一次；
     * 读取失败只影响监控，不改变已提交的调度/任务结果，也不进入业务事务。
     */
    private void recordTaskDuration(String space,UUID runId){
        if(runId==null||metrics==null)return;
        try{
            var terminal=dispatch.runOutcome(space,runId);
            if(terminal==null)return;
            Object status=terminal.get("status"),duration=terminal.get("duration_ms");
            if(status==null||!(duration instanceof Number millis))return;
            metrics.taskOutcome(status.toString(),millis.longValue());
        }catch(RuntimeException unavailable){
            log.debug("复算任务耗时读取失败 run={} cause={}",runId,unavailable.getClass().getSimpleName());
        }
    }
    private static boolean retryable(Throwable failure){
        for(Throwable cause=failure;cause!=null;cause=cause.getCause()){
            if(cause instanceof org.springframework.dao.TransientDataAccessException||cause instanceof org.springframework.dao.RecoverableDataAccessException)return true;
            if(cause instanceof java.sql.SQLException sql){
                String state=Objects.toString(sql.getSQLState(),"");
                if(state.startsWith("08")||state.startsWith("40")||state.startsWith("53")||state.startsWith("57P")||state.equals("55P03")||state.equals("P0206"))return true;
            }
        }
        return false;
    }
    @jakarta.annotation.PreDestroy public void close(){pool.shutdown();}
}
