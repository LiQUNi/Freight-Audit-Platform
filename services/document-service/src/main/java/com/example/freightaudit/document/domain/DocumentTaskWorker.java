package com.example.freightaudit.document.domain;

import com.example.freightaudit.document.domain.mapper.DocumentQueueMapper;
import com.example.freightaudit.document.parser.DocumentParser;
import com.example.freightaudit.document.security.AuthorityClient;
import com.example.freightaudit.document.security.DocumentApiException;
import com.example.freightaudit.document.security.TenantContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 领取并执行排队任务：数据库条件更新保证多进程只有一个执行者，租约 600 s，
 * 崩溃或退出后由 recover_document_tasks 恢复；每次领取与交接前向 authority 复核当前身份。
 * 解析在事务外运行；候选、任务状态与交接待发在同一个本地事务提交。
 * 所有状态写入都带租约所有者，租约过期被接管后旧执行者写入 0 行并停止。
 */
@Component
public class DocumentTaskWorker {
    private static final Logger log=LoggerFactory.getLogger(DocumentTaskWorker.class);
    private static final int LEASE_SECONDS=600;
    private final DocumentRepository tasks;
    private final CandidateWriter candidates;
    private final DocumentParser parser;
    private final AuthorityClient authority;
    private final DocumentQueueMapper queue;
    private final boolean enabled;
    private final String instance=UUID.randomUUID().toString();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(runnable->{
        var thread=new Thread(runnable,"document-task-worker");thread.setDaemon(true);return thread;
    });
    private final AtomicBoolean busy=new AtomicBoolean();
    private final AtomicReference<UUID> running=new AtomicReference<>();
    private final AtomicReference<Thread> runningThread=new AtomicReference<>();
    private final AtomicReference<String> lease=new AtomicReference<>();

    public DocumentTaskWorker(DocumentRepository tasks,CandidateWriter candidates,DocumentParser parser,
            AuthorityClient authority,DocumentQueueMapper queue,
            @Value("${document.worker.enabled:true}") boolean enabled,
            @Value("${document.role:all}") String role,
            @Value("${document.bootstrap-only:false}") boolean bootstrap){
        this.tasks=tasks;this.candidates=candidates;this.parser=parser;this.authority=authority;this.queue=queue;
        this.enabled=enabled&&!bootstrap&&runsWorker(role);
    }
    private static boolean runsWorker(String role){return "all".equals(role)||"worker".equals(role);}
    public boolean isEnabled(){return enabled;}
    @jakarta.annotation.PreDestroy void shutdown(){executor.shutdownNow();}

    @EventListener(ApplicationReadyEvent.class)
    public void startup(){
        if(!enabled)return;
        try{recover(false);}catch(Exception failure){log.warn("文档任务启动恢复未完成：{}",failure.toString());}
        poll();
    }
    @Scheduled(fixedDelayString="${document.poll-ms:2000}")
    public void poll(){
        if(!enabled||running.get()!=null)return;
        try{executor.execute(this::processOne);}catch(RejectedExecutionException ignored){}
    }
    public boolean processOne(){
        if(!busy.compareAndSet(false,true))return false;
        try{
            if(running.get()!=null)return false;
            var rows=queue.queue();
            for(var row:rows){
                UUID id=(UUID)row.get("id");
                var tenant=new TenantContext((String)row.get("space"),(String)row.get("created_by"),
                    (String)row.get("created_role"));
                try{
                    authorize(tenant,id);
                }catch(Revoked revoked){
                    tasks.cancelOutsideTenant(id,"AUTHORIZATION_REVOKED");
                    continue;
                }catch(Paused paused){
                    log.warn("authority 不可达，暂停领取新任务：{}",paused.getMessage());
                    return false;
                }
                String owner=instance+":"+Thread.currentThread().getId();
                if(!tasks.claim(tenant,id,owner,LEASE_SECONDS))continue;
                lease.set(owner);running.set(id);
                try{execute(tenant,id,owner);}finally{running.set(null);lease.set(null);}
                return true;
            }
            return false;
        }finally{busy.set(false);}
    }
    public void recover(boolean force){
        int recovered=tasks.recover(force);
        if(recovered>0)log.info("恢复{}个未完成的文档任务",recovered);
    }
    public UUID runningTask(){return running.get();}
    public void interrupt(UUID id){
        Thread thread=runningThread.get();
        if(id.equals(running.get())&&thread!=null)thread.interrupt();
    }
    private void execute(TenantContext tenant,UUID id,String owner){
        Thread thread=Thread.currentThread();runningThread.set(thread);
        try{
            var receipt=tasks.task(tenant,id);
            IntConsumer progress=done->{
                if(tasks.cancellationRequested(tenant,id))throw new Cancelled();
                if(!tasks.progress(tenant,id,owner,done,0))throw new LeaseLost();
            };
            String kind=receipt.kind();
            if(DocumentRepository.IMAGE.equals(kind)||DocumentRepository.BILL_IMAGE.equals(kind)){
                var parts=tasks.imageParts(tenant,id);
                try(var parsed=parser.parseImages(parts.size(),directory->{
                    for(int index=0;index<parts.size();index++){
                        String name=String.format(java.util.Locale.ROOT,"input-%03d.png",index+1);
                        try(var output=java.nio.file.Files.newOutputStream(directory.resolve(name),java.nio.file.StandardOpenOption.CREATE_NEW)){
                            tasks.copySource(tenant,parts.get(index),output);
                        }
                    }
                },progress)){
                    complete(tenant,receipt,parsed,"IMAGE",owner);
                }
            }else if(DocumentRepository.BILL_PDF.equals(kind)){
                byte[] bytes=tasks.sourceBytes(tenant,receipt.sourceDocumentId(),DocumentIntakeService.MAX_BYTES);
                try(var parsed=parser.parse(bytes,progress)){
                    complete(tenant,receipt,parsed,"PDF",owner);
                }
            }else if(DocumentRepository.DOCX.equals(kind)){
                byte[] bytes=tasks.sourceBytes(tenant,receipt.sourceDocumentId(),DocumentIntakeService.MAX_BYTES);
                try(var parsed=parser.parseDocx(bytes,progress)){
                    if("READY".equals(parsed.status)){
                        requireAuthority(tenant,id);
                        tasks.finish(tenant,()->{
                            UUID candidate=candidates.contractFromDocx(tenant,receipt.sha256(),receipt.filename(),parsed);
                            if(!tasks.ready(tenant,id,owner,candidate,parsed.blocks.size(),parsed.metrics))throw new LeaseLost();
                            handoff(tenant,id,candidate,receipt,"DOCX",parsed.blocks.size(),parsed.metrics);
                            return null;
                        });
                    }else tasks.fail(tenant,id,owner,parsed.reason,parsed.metrics);
                }
            }else{
                byte[] bytes=tasks.sourceBytes(tenant,receipt.sourceDocumentId(),DocumentIntakeService.MAX_BYTES);
                try(var parsed=parser.parse(bytes,progress)){
                    complete(tenant,receipt,parsed,"PDF",owner);
                }
            }
        }catch(Cancelled cancelled){
            Thread.interrupted();tasks.completeCancel(tenant,id,owner);
        }catch(LeaseLost lost){
            if(tasks.cancellationRequested(tenant,id)){tasks.completeCancel(tenant,id,owner);return;}
            log.warn("文档任务{}的租约已被接管，旧执行者停止写入",id);
        }catch(Revoked revoked){
            tasks.cancelOutsideTenant(id,"AUTHORIZATION_REVOKED");
            log.info("文档任务{}的上传账号权限已撤销，任务终止且不产生候选",id);
        }catch(Paused paused){
            log.warn("文档任务{}交接前 authority 不可达，保持 RUNNING 等待租约恢复：{}",id,paused.getMessage());
        }catch(Exception failure){
            boolean interrupted=Thread.interrupted();
            try{
                if(tasks.cancellationRequested(tenant,id)){tasks.completeCancel(tenant,id,owner);return;}
                log.warn("文档任务{}处理失败：{}",id,failure.toString());
                tasks.fail(tenant,id,owner,classify(failure),Map.of());
            }catch(Exception second){
                log.error("文档任务{}失败状态未写入：{}",id,second.toString());
            }finally{if(interrupted)Thread.currentThread().interrupt();}
        }finally{
            runningThread.compareAndSet(thread,null);
        }
    }
    private void complete(TenantContext tenant,DocumentRepository.Receipt receipt,
            DocumentParser.Parsed parsed,String sourceKind,String owner){
        if(!"READY".equals(parsed.status)){tasks.fail(tenant,receipt.id(),owner,parsed.reason,parsed.metrics);return;}
        requireAuthority(tenant,receipt.id());
        tasks.finish(tenant,()->{
            UUID candidate=receipt.kind().startsWith("BILL_")
                ?billCandidate(tenant,receipt,parsed,sourceKind)
                :("IMAGE".equals(sourceKind)
                    ?candidates.contractFromImage(tenant,receipt.sha256(),receipt.filename(),parsed)
                    :candidates.contractFromPdf(tenant,receipt.sha256(),receipt.filename(),parsed));
            if(!tasks.ready(tenant,receipt.id(),owner,candidate,parsed.pages.size(),parsed.metrics))throw new LeaseLost();
            handoff(tenant,receipt.id(),candidate,receipt,sourceKind,parsed.pages.size(),parsed.metrics);
            return null;
        });
    }
    private UUID billCandidate(TenantContext tenant,DocumentRepository.Receipt receipt,DocumentParser.Parsed parsed,String sourceKind){
        var context=tasks.context(tenant,receipt.id());
        String carrier=Objects.toString(context.get("carrier"),""),contract=Objects.toString(context.get("contract"),""),
            statement=Objects.toString(context.get("statement"),"");
        return "IMAGE".equals(sourceKind)
            ?candidates.billFromImage(tenant,receipt.id(),receipt.sourceDocumentId(),receipt.sha256(),receipt.filename(),
                carrier,contract,statement,parsed.pages)
            :candidates.billFromPdf(tenant,receipt.id(),receipt.sourceDocumentId(),receipt.sha256(),receipt.filename(),
                carrier,contract,statement,parsed.pages);
    }
    /** ExtractionReady 待发事件：只描述已提交事实，不携带原件字节或模型原文。 */
    private void handoff(TenantContext tenant,UUID task,UUID candidate,DocumentRepository.Receipt receipt,
            String sourceKind,int evidenceCount,Map<String,String> metrics){
        var payload=new LinkedHashMap<String,Object>();
        payload.put("taskId",task.toString());
        payload.put("extractionId",candidate.toString());
        payload.put("candidateId",candidate.toString());
        payload.put("kind",receipt.kind());
        payload.put("sourceKind",sourceKind);
        payload.put("sourceDocumentId",receipt.sourceDocumentId().toString());
        payload.put("sourceSha256",receipt.sha256());
        payload.put("parseStatus","READY");
        payload.put("evidenceCount",evidenceCount);
        payload.put("metrics",metrics==null?Map.of():metrics);
        // 宿主只读候选投影需要用途/提交人：账单与合同在宿主列表与复核入口不同。
        payload.put("purpose",receipt.kind().startsWith("BILL_")?"BILL":"CONTRACT");
        payload.put("actor",tenant.actor());
        payload.put("context",tasks.context(tenant,task));
        tasks.handoffPending(tenant,task,candidate,payload);
    }
    /** 领取/交接前复核：拒绝则终止，不可达则暂停，不伪造成功也不改变任务状态。 */
    private void authorize(TenantContext tenant,UUID id){
        try{
            authority.verifyBackground(tenant.tenant(),tenant.actor(),tenant.organizationRole(),id);
        }catch(DocumentApiException failure){
            if(failure.status()>=500)throw new Paused(failure.getMessage());
            throw new Revoked();
        }
    }
    private void requireAuthority(TenantContext tenant,UUID id){authorize(tenant,id);}
    private static String classify(Exception failure){
        if(failure instanceof IllegalStateException)return "PROCESSING_BUSY";
        return "WORKER_FAILED";
    }
    private static final class Cancelled extends RuntimeException {Cancelled(){super("任务已取消",null,false,false);}}
    private static final class LeaseLost extends RuntimeException {LeaseLost(){super("租约已被接管",null,false,false);}}
    private static final class Revoked extends RuntimeException {Revoked(){super("授权已撤销",null,false,false);}}
    private static final class Paused extends RuntimeException {Paused(String message){super(message,null,false,false);}}
}
