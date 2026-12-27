package com.example.freightaudit.audit.batch;

import static com.example.freightaudit.audit.Json.*;
import com.example.freightaudit.audit.ingestion.AuditStore;
import com.example.freightaudit.audit.reconciliation.*;
import com.example.freightaudit.audit.analytics.CarrierStatistics;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.PlatformTransactionManager;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

@Configuration
public class AuditBatch {
    private final AuditStore store;
    private final UpsAuditEngine ups;
    private final ParcelAuditEngine parcel;
    private final CarrierStatistics statistics;
    private final ObservationRegistry observations;
    private final Map<UUID,List<AuditResult>> cache=new ConcurrentHashMap<>();
    private final JobRepository repository;
    public AuditBatch(AuditStore store,UpsAuditEngine ups,ParcelAuditEngine parcel,CarrierStatistics statistics,ObservationRegistry observations,JobRepository repository) {
        this.store=store;this.ups=ups;this.parcel=parcel;this.statistics=statistics;this.observations=observations;
        this.repository=repository;
    }
    public List<AuditResult> calculate(UUID dataset) {
        var input=store.dataset(dataset);
        return Observation.createNotStarted("audit.calculate",observations).observe(()->s(input,"kind").equals("UPS")?ups.audit(input):parcel.audit(input));
    }
    @Bean Job freightJob(JobRepository repository,PlatformTransactionManager tx) {
        var step=new StepBuilder("reconcile",repository).tasklet((contribution,context)->{
            var execution=contribution.getStepExecution();
            if(execution.getStartTime().isBefore(LocalDateTime.now().minusHours(1))) throw new IllegalStateException("批次超过一小时处理时限");
            UUID run=UUID.fromString(execution.getJobParameters().getString("runId"));
            UUID dataset=UUID.fromString(execution.getJobParameters().getString("datasetId"));
            var values=cache.computeIfAbsent(run,key->calculate(dataset));
            var state=execution.getExecutionContext();
            int offset=state.getInt("offset",0);
            int end=Math.min(offset+100,values.size());
            store.saveResults(run,values.subList(offset,end));
            state.putInt("offset",end);
            store.jdbc().update("update audit_run set completed_count=?,status='RUNNING' where id=?",end,run);
            if(end<values.size()) return RepeatStatus.CONTINUABLE;
            var analyzed=Observation.createNotStarted("audit.statistics",observations).highCardinalityKeyValue("run.id",run.toString()).observe(()->statistics.analyze(values));
            store.jdbc().update("update audit_run set statistics=?::jsonb,status='COMPLETED',finished_at=now(),error=null where id=?",write(analyzed),run);
            cache.remove(run);
            return RepeatStatus.FINISHED;
        },tx).build();
        return new JobBuilder("freightAudit",repository).start(step).build();
    }
    private final java.util.concurrent.ExecutorService pool=java.util.concurrent.Executors.newSingleThreadExecutor();
    @jakarta.annotation.PreDestroy void closePool(){pool.shutdown();}
    public UUID enqueue(UUID dataset,JobOperator launcher,Job job,String actor) {
        UUID run=create(dataset,actor);
        dispatch(run,dataset,launcher,job,actor);
        return run;
    }
    public void dispatch(UUID run,UUID dataset,JobOperator launcher,Job job,String actor) {
        // audit 无浏览器安全上下文：把入口线程已复核的身份显式带入执行线程。
        var identity=com.example.freightaudit.audit.security.IdentityContext.current();
        pool.execute(()->com.example.freightaudit.audit.security.IdentityContext.with(
                identity==null?"":identity.space(),actor,
                identity==null?null:identity.organizationRole(),
                identity==null?null:identity.platformRole(),()->{
            try { execute(run,dataset,launcher,job,actor); }
            catch(Exception e){store.event(actor,"RUN_FAILURE",run.toString(),Map.of("error",e.getClass().getSimpleName()));}
            return null;
        }));
    }
    private UUID create(UUID dataset,String actor) {
        UUID run=UUID.randomUUID();
        store.dataset(dataset);
        store.jdbc().update("insert into audit_run(id,dataset_id,status,rule_version,as_of_date,initiated_by) values(?,?,'STARTING','java-3',?,?)",run,dataset,LocalDate.now(ZoneOffset.UTC),actor);
        store.event(actor,"RUN_CREATED",run.toString(),Map.of("datasetId",dataset));
        return run;
    }
    public UUID start(UUID dataset,JobOperator launcher,Job job,String actor) throws Exception {
        UUID run=create(dataset,actor);
        execute(run,dataset,launcher,job,actor);
        return run;
    }
    // One in-process executor also covers scheduler and synchronous entry points.
    // Concurrent SERIALIZABLE Spring Batch metadata creation can abort unrelated
    // tenants. Keep repository isolation intact; lease fencing remains R4-05 work.
    public synchronized void execute(UUID run,UUID dataset,JobOperator launcher,Job job,String actor) throws Exception {
        var parameters=new JobParametersBuilder().addString("runId",run.toString()).addString("datasetId",dataset.toString()).toJobParameters();
        try {
            var execution=launcher.start(job,parameters);
            store.jdbc().update("update audit_run set job_execution_id=? where id=?",execution.getId(),run);
            if(!execution.getExitStatus().getExitCode().equals("COMPLETED")) {
                store.jdbc().update("update audit_run set status='FAILED',error=? where id=?","批次未完成，请检查任务日志",run);
            }
        } catch(Exception e) {
            store.jdbc().update("update audit_run set status='FAILED',error=? where id=?",e.getClass().getSimpleName(),run);
            throw e;
        } finally { cache.remove(run); }
    }
    public void recoverOrphans(JobOperator operator) {
        // Directory rows contain no business content; recovery enters each tenant separately.
        var directory=store.jdbc().queryForList("select * from audit_open_runs()");
        Map<String,String> tenants=new HashMap<>();
        for(var row:directory)tenants.put(row.get("id").toString(),row.get("space").toString());
        for(var execution:repository.findRunningJobExecutions("freightAudit")) {
            String run=execution.getJobParameters().getString("runId");
            if(!tenants.containsKey(run))continue;
            // Relation runs have their own lease/fencing recovery, including on startup.
            boolean legacy=store.scheduledSpace(tenants.get(run),()->store.jdbc().queryForObject(
                "select count(*) from audit_run where id=? and input_revision_id is null",Integer.class,UUID.fromString(run))==1);
            if(!legacy)continue;
            operator.recover(execution);
            store.scheduledSpace(tenants.get(run),()->{
                store.jdbc().update("update audit_run set status='FAILED',error=? where id=? and input_revision_id is null", "上次进程异常退出，可从已提交检查点恢复",UUID.fromString(run));
                store.recoveryEvent("ORPHAN_RECOVERED",run,Map.of("executionId",execution.getId()));
                return null;
            });
        }
        // Also handle an exit between creating audit_run and starting the Spring Batch execution.
        for(var row:directory)store.scheduledSpace(row.get("space").toString(),()->{
            if(store.jdbc().update("update audit_run set status='FAILED',error=? where id=? and input_revision_id is null and status in ('STARTING','RUNNING')", "进程启动时发现未完成批次，可安全恢复",row.get("id"))==1)
                store.recoveryEvent("ORPHAN_RUN_RECOVERED",row.get("id").toString(),Map.of());
            return null;
        });
    }
    @Bean Object startupRecovery(JobOperator operator,@Value("${audit.recover-on-startup:false}") boolean enabled,
            @Value("${audit.role:all}") String role) {
        boolean active=enabled&&com.example.freightaudit.audit.security.AuditRole.runsWebComponents(role);
        return new Object() {
            @EventListener(ApplicationReadyEvent.class) public void ready() {if(active) recoverOrphans(operator);}
        };
    }
    @Value("${audit.role:all}")
    private String role="all";
    @Bean Object dailyTask(JobOperator launcher,Job job,@Value("${audit.schedule.enabled}") boolean enabled,
            @Value("${audit.retry-delay-ms:120000}") long retryDelay) {
        boolean active=enabled&&com.example.freightaudit.audit.security.AuditRole.runsWebComponents(role);
        return new Object() {
            @Scheduled(cron="${audit.schedule.cron}",zone="UTC")
            public void trigger() {
                if(!active) return;
                for(var dataset:store.jdbc().queryForList("select * from audit_due_datasets()")) store.scheduledSpace(dataset.get("space").toString(),()->{
                    UUID run=create((UUID)dataset.get("id"),"scheduler");
                    for(int attempt=0;attempt<3;attempt++) {
                        try {
                            execute(run,(UUID)dataset.get("id"),launcher,job,"scheduler");
                            String status=store.jdbc().queryForObject("select status from audit_run where id=?",String.class,run);
                            if("COMPLETED".equals(status)) break;
                            throw new IllegalStateException("Scheduled audit failed");
                        }
                        catch(Exception e) {
                            store.event("scheduler","RUN_FAILURE",dataset.get("id").toString(),Map.of("attempt",attempt+1,"error",e.getClass().getSimpleName()));
                            if(attempt==2)store.event("scheduler","RUN_EXHAUSTED",run.toString(),Map.of("attempts",3,"datasetId",dataset.get("id"),"message","自动重试已耗尽，请在任务页处理失败批次"));
                            if(attempt<2) try { Thread.sleep(Math.max(1,retryDelay)); } catch(InterruptedException interrupted) { Thread.currentThread().interrupt();return false; }
                        }
                    }
                    return true;
                });
            }
        };
    }
}
