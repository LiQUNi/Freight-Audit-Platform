package com.example.freightaudit.contract;

import com.example.freightaudit.boundary.CandidateHandoff;
import com.example.freightaudit.boundary.IdentityAccess;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.IntConsumer;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Claims queued receipts, keeps a lease and runs the bounded document worker outside a transaction. */
@Component
public class DocumentTaskWorker {
    private static final Logger log=LoggerFactory.getLogger(DocumentTaskWorker.class);
    private final DocumentTaskRepository tasks;
    private final CandidateHandoff handoff;
    private final DocumentParser parser;
    private final IdentityAccess identity;
    private final JdbcTemplate jdbc;
    private final com.example.freightaudit.security.AlertRepository alerts;
    private final boolean enabled;
    private final String instance=UUID.randomUUID().toString();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(runnable->{
        var thread=new Thread(runnable,"document-task-worker");thread.setDaemon(true);return thread;
    });
    private final AtomicBoolean busy=new AtomicBoolean();
    private final AtomicReference<UUID> running=new AtomicReference<>();
    private final AtomicReference<Thread> runningThread=new AtomicReference<>();
    public DocumentTaskWorker(DocumentTaskRepository tasks,CandidateHandoff handoff,DocumentParser parser,
            IdentityAccess identity,JdbcTemplate jdbc,
            com.example.freightaudit.security.AlertRepository alerts,
            boolean enabled){
        this(tasks,handoff,parser,identity,jdbc,alerts,enabled,"all");
    }
    @org.springframework.beans.factory.annotation.Autowired
    public DocumentTaskWorker(DocumentTaskRepository tasks,CandidateHandoff handoff,DocumentParser parser,
            IdentityAccess identity,JdbcTemplate jdbc,
            com.example.freightaudit.security.AlertRepository alerts,
            @Value("${audit.document.worker.enabled:true}") boolean enabled,
            @Value("${audit.role:all}") String role){
        this.tasks=tasks;this.handoff=handoff;this.parser=parser;this.identity=identity;this.jdbc=jdbc;
        this.alerts=alerts;
        this.enabled=enabled&&com.example.freightaudit.security.AuditRole.runsWebComponents(role);
    }
    public boolean isEnabled(){return enabled;}
    @jakarta.annotation.PreDestroy void shutdown(){executor.shutdownNow();}

    @EventListener(ApplicationReadyEvent.class)
    public void startup(){
        if(!enabled)return;
        try{recover(true);}catch(Exception e){log.warn("文档任务启动恢复未完成：{}",e.toString());}
        poll();
    }
    @Scheduled(fixedDelayString="${audit.document.poll-ms:2000}")
    public void poll(){
        if(!enabled||running.get()!=null)return;
        try{executor.execute(this::processOne);}catch(RejectedExecutionException ignored){}
    }
    /** Runs one queued receipt synchronously; used by the scheduler and by integration tests. */
    public boolean processOne(){
        // A background task must not inherit an interactive request identity.
        var previous=org.springframework.security.core.context.SecurityContextHolder.getContext();
        org.springframework.security.core.context.SecurityContextHolder.setContext(org.springframework.security.core.context.SecurityContextHolder.createEmptyContext());
        try{return processOneInBackground();}
        finally{org.springframework.security.core.context.SecurityContextHolder.setContext(previous);}
    }
    private boolean processOneInBackground(){
        if(!busy.compareAndSet(false,true))return false;
        try{
            if(running.get()!=null)return false;
            var rows=jdbc.queryForList("select * from audit_document_queue()");
            for(var row:rows){
                UUID id=(UUID)row.get("id");
                TenantContext tenant;
                try{tenant=identity.backgroundActor((String)row.get("space"),(String)row.get("created_by"),(String)row.get("created_role"));}
                catch(org.springframework.security.access.AccessDeniedException e){tasks.cancelOutsideTenant(id,"AUTHORIZATION_REVOKED");continue;}
                catch(com.example.freightaudit.security.IdentityUnavailableException paused){
                    log.warn("identity 不可达，暂停领取文档任务：{}",paused.getMessage());
                    return false;
                }
                if(!tasks.claim(tenant,id,instance+":"+Thread.currentThread().getId(),600))continue;
                running.set(id);
                try{execute(tenant,id);}finally{running.set(null);}
                return true;
            }
            return false;
        }finally{busy.set(false);}
    }
    public void recover(boolean force){
        int recovered=jdbc.queryForObject("select audit_recover_document_tasks(?)",Integer.class,force);
        if(recovered>0)log.info("恢复{}个未完成的文档任务",recovered);
    }
    public UUID runningTask(){return running.get();}
    public void interrupt(UUID id){
        Thread thread=runningThread.get();
        if(id.equals(running.get())&&thread!=null)thread.interrupt();
    }
    private void execute(TenantContext tenant,UUID id){
        Thread thread=Thread.currentThread();runningThread.set(thread);
        try{
            var receipt=tasks.task(tenant,id);
            byte[] bytes=null;
            IntConsumer progress=done->{
                if(tasks.cancellationRequested(tenant,id))throw new Cancelled();
                tasks.progress(tenant,id,done,0);
            };
            String kind=receipt.kind();
            if(DocumentTaskRepository.IMAGE.equals(kind)||DocumentTaskRepository.BILL_IMAGE.equals(kind)){
                var parts=tasks.imageParts(tenant,id);
                try(var parsed=parser.parseImages(parts.size(),directory->{
                    for(int index=0;index<parts.size();index++){
                        String name=String.format(java.util.Locale.ROOT,"input-%03d.png",index+1);
                        try(var output=java.nio.file.Files.newOutputStream(directory.resolve(name),java.nio.file.StandardOpenOption.CREATE_NEW)){
                            tasks.copySource(tenant,parts.get(index),output);
                        }
                    }
                },progress)){
                    if("READY".equals(parsed.status))tasks.finish(tenant,()->{
                        UUID candidate=DocumentTaskRepository.BILL_IMAGE.equals(kind)
                            ?handoff.billFromImage(tenant,id,receipt.sourceDocumentId(),receipt.sha256(),receipt.filename(),
                                contextText(tenant,id,"carrier"),contextText(tenant,id,"contract"),
                                contextText(tenant,id,"statement"),parsed.pages)
                            :handoff.contractFromImage(tenant,receipt.sha256(),receipt.filename(),parsed);
                        tasks.ready(tenant,id,candidate,parsed.pages.size(),parsed.metrics);
                        return null;
                    });
                    else tasks.fail(tenant,id,parsed.reason,parsed.metrics);
                }
            }else if(DocumentTaskRepository.BILL_PDF.equals(kind)){
                bytes=tasks.sourceBytes(tenant,receipt.sourceDocumentId(),DocumentTaskService.MAX_BYTES);
                try(var parsed=parser.parse(bytes,progress)){
                    if("READY".equals(parsed.status))tasks.finish(tenant,()->{
                        UUID candidate=handoff.billFromPdf(tenant,id,receipt.sourceDocumentId(),receipt.sha256(),receipt.filename(),
                            contextText(tenant,id,"carrier"),contextText(tenant,id,"contract"),
                            contextText(tenant,id,"statement"),parsed.pages);
                        tasks.ready(tenant,id,candidate,parsed.pages.size(),parsed.metrics);
                        return null;
                    });
                    else tasks.fail(tenant,id,parsed.reason,parsed.metrics);
                }
            }else{
                bytes=tasks.sourceBytes(tenant,receipt.sourceDocumentId(),DocumentTaskService.MAX_BYTES);
                if(DocumentTaskRepository.DOCX.equals(kind)){
                    try(var parsed=parser.parseDocx(bytes,progress)){
                        if("READY".equals(parsed.status))tasks.finish(tenant,()->{
                            UUID candidate=handoff.contractFromDocx(tenant,receipt.sha256(),receipt.filename(),parsed);
                            tasks.ready(tenant,id,candidate,parsed.blocks.size(),parsed.metrics);
                            return null;
                        });
                        else tasks.fail(tenant,id,parsed.reason,parsed.metrics);
                    }
                }else{
                    try(var parsed=parser.parse(bytes,progress)){
                        if("READY".equals(parsed.status))tasks.finish(tenant,()->{
                            UUID candidate=handoff.contractFromPdf(tenant,receipt.sha256(),receipt.filename(),parsed);
                            tasks.ready(tenant,id,candidate,parsed.pages.size(),parsed.metrics);
                            return null;
                        });
                        else tasks.fail(tenant,id,parsed.reason,parsed.metrics);
                    }
                }
            }
        }catch(Cancelled cancelled){
            Thread.interrupted();tasks.completeCancel(tenant,id);
        }catch(Exception failure){
            boolean interrupted=Thread.interrupted();
            try{
                if(tasks.cancellationRequested(tenant,id)){tasks.completeCancel(tenant,id);return;}
                var denied=cause(failure,org.springframework.security.access.AccessDeniedException.class);
                if(denied!=null){tasks.cancelOutsideTenant(id,"AUTHORIZATION_REVOKED");return;}
                log.warn("文档任务{}处理失败：{}",id,failure.toString());
                tasks.fail(tenant,id,classify(failure),Map.of());
            }catch(Exception second){
                log.error("文档任务{}失败状态未写入：{}",id,second.toString());
            }finally{if(interrupted)Thread.currentThread().interrupt();}
        }finally{
            recordAlert(tenant,id);
            runningThread.compareAndSet(thread,null);
        }
    }
    /** D10: a failed receipt raises one inbox alert; a later success resolves it. */
    private void recordAlert(TenantContext tenant,UUID id){
        if(alerts==null)return;
        try{
            com.example.freightaudit.security.TenantDataSource.inWorker(tenant.tenant(),()->{
                var rows=jdbc.queryForList("select status,diagnostic,kind,filename from document_task where space=? and id=?",
                    tenant.tenant(),id);
                if(rows.isEmpty())return null;
                var task=rows.getFirst();
                String status=String.valueOf(task.get("status"));
                if("FAILED".equals(status)){
                    String code=String.valueOf(task.getOrDefault("diagnostic","TASK_FAILED"));
                    alerts.raise(tenant,"DOCUMENT_TASK",id.toString(),code,"WARNING",
                        "文档任务失败："+code,Map.of("kind",String.valueOf(task.getOrDefault("kind","")),
                            "filename",String.valueOf(task.getOrDefault("filename",""))));
                }else if("READY".equals(status)){
                    alerts.resolveByBusiness(tenant,id.toString(),"");
                }
                return null;
            });
        }catch(Exception ignored){
            log.debug("文档任务{}告警状态未同步：{}",id,ignored.toString());
        }
    }
    private String contextText(TenantContext tenant,UUID id,String key){
        return Objects.toString(tasks.context(tenant,id).get(key),"");
    }
    private static String classify(Exception failure){
        if(failure instanceof IllegalStateException)return "PROCESSING_BUSY";
        if(failure instanceof java.io.IOException)return "WORKER_FAILED";
        return "WORKER_FAILED";
    }
    private static <T extends Throwable> T cause(Throwable failure,Class<T> type){
        for(Throwable current=failure;current!=null;current=current.getCause())if(type.isInstance(current))return type.cast(current);
        return null;
    }
    private static final class Cancelled extends RuntimeException {Cancelled(){super("任务已取消",null,false,false);}}
}
