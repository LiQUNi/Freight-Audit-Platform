package com.example.freightaudit.contract;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.contract.mapper.DocumentTaskMapper;
import com.example.freightaudit.security.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

/** Persistent receipt/parse task storage. Every operation requires a verified tenant. */
@Repository
public class DocumentTaskRepository {
    public static final String PDF="CONTRACT_PDF",DOCX="CONTRACT_DOCX",IMAGE="CONTRACT_IMAGE",BILL_PDF="BILL_PDF",BILL_IMAGE="BILL_IMAGE";
    public static final int MAX_PENDING_PER_SPACE=3,MAX_BACKLOG=20,MAX_IMAGES=10,MAX_SAVED_PER_SPACE=100;
    public static final long MAX_SPACE_BYTES=1024L*1024*1024,MAX_INSTANCE_BYTES=10L*1024*1024*1024;
    private final DocumentTaskMapper tasks;
    private final TenantTransactions transactions;
    public DocumentTaskRepository(DocumentTaskMapper tasks,TenantTransactions transactions){this.tasks=tasks;this.transactions=transactions;}

    public record Receipt(UUID id,String kind,String status,String sha256,String filename,UUID candidateId,UUID sourceDocumentId,String diagnostic,int progressDone,int progressTotal,int attempts) {}

    public Receipt receive(TenantContext tenant,String kind,String sha256,String filename,String mediaType,long size,InputStream content) throws IOException {
        return receive(tenant,kind,sha256,filename,mediaType,size,content,Map.of());
    }
    public Receipt receive(TenantContext tenant,String kind,String sha256,String filename,String mediaType,long size,InputStream content,
            Map<String,Object> context) throws IOException {
        return transactions.write(tenant,()->{
            var existing=tasks.taskExisting(tenant.tenant(),kind,sha256);
            if(!existing.isEmpty())return receipt(existing.getFirst());
            int pending=tasks.taskPendingCount(tenant.tenant());
            if(pending>=MAX_PENDING_PER_SPACE)throw new IllegalStateException("当前空间已有"+MAX_PENDING_PER_SPACE+"个文档在排队或处理，请等待完成后再上传");
            quota(tenant,size);
            int backlog=tasks.taskBacklog();
            if(backlog>=MAX_BACKLOG)throw new IllegalStateException("平台文档处理队列已满，请稍后重试");
            String documentKind=documentKind(kind);
            UUID source=tasks.taskSourceId(tenant.tenant(),documentKind,sha256).stream().findFirst().orElse(null);
            if(source==null){
                source=UUID.randomUUID();UUID document=source;
                tasks.taskInsertSource(document,tenant.tenant(),documentKind,sha256,mediaType,filename,size,tenant.actor(),bytes(content));
            }
            UUID id=UUID.randomUUID();
            tasks.taskInsertTask(id,tenant.tenant(),kind,sha256,filename,mediaType,size,source,tenant.actor(),tenant.organizationRole(),write(context));
            event(tenant,"DOCUMENT_TASK_QUEUED",id,Map.of("kind",kind,"bytes",size));
            return new Receipt(id,kind,"QUEUED",sha256,filename,null,source,"",0,0,0);
        });
    }
    /** One ordered image group: every part is its own immutable original, the task keeps the group identity. */
    public record Part(String filename,String mediaType,long size,String sha256,Path content) {}
    public Receipt receiveImages(TenantContext tenant,String kind,String groupSha256,List<Part> parts,Map<String,Object> context) throws IOException {
        if(parts.isEmpty()||parts.size()>MAX_IMAGES)throw new IllegalArgumentException("一次上传1至10张图片");
        return transactions.write(tenant,()->{
            var existing=tasks.taskExisting(tenant.tenant(),kind,groupSha256);
            if(!existing.isEmpty())return receipt(existing.getFirst());
            int pending=tasks.taskPendingCount(tenant.tenant());
            if(pending>=MAX_PENDING_PER_SPACE)throw new IllegalStateException("当前空间已有"+MAX_PENDING_PER_SPACE+"个文档在排队或处理，请等待完成后再上传");
            quota(tenant,parts.stream().mapToLong(Part::size).sum());
            int backlog=tasks.taskBacklog();
            if(backlog>=MAX_BACKLOG)throw new IllegalStateException("平台文档处理队列已满，请稍后重试");
            String documentKind=documentKind(kind);
            var sources=new ArrayList<UUID>();
            long total=0;
            for(var part:parts){
                total+=part.size();
                UUID source=tasks.taskSourceId(tenant.tenant(),documentKind,part.sha256()).stream().findFirst().orElse(null);
                if(source==null){
                    source=UUID.randomUUID();UUID document=source;
                    byte[] content;
                    try{content=Files.readAllBytes(part.content());}
                    catch(IOException e){throw new UncheckedIOException(e);}
                    tasks.taskInsertSource(document,tenant.tenant(),documentKind,part.sha256(),part.mediaType(),part.filename(),part.size(),tenant.actor(),content);
                }
                sources.add(source);
            }
            UUID id=UUID.randomUUID();
            tasks.taskInsertTask(id,tenant.tenant(),kind,groupSha256,parts.getFirst().filename()+(parts.size()>1?" 等"+parts.size()+"张":""),
                "image/png",total,sources.getFirst(),tenant.actor(),tenant.organizationRole(),write(context));
            for(int index=0;index<sources.size();index++)
                tasks.taskInsertTaskImage(tenant.tenant(),id,index+1,sources.get(index));
            event(tenant,"DOCUMENT_TASK_QUEUED",id,Map.of("kind",kind,"bytes",total,"images",parts.size()));
            return new Receipt(id,kind,"QUEUED",groupSha256,parts.getFirst().filename(),null,sources.getFirst(),"",0,0,0);
        });
    }
    private static String documentKind(String kind){
        return kind.startsWith("BILL_")?"INVOICE":"CONTRACT";
    }
    /** Approved per-tenant and per-instance disk budgets plus the saved-but-unconfirmed cap. */
    private void quota(TenantContext tenant,long size){
        int saved=tasks.taskSavedCount(tenant.tenant());
        if(saved>=MAX_SAVED_PER_SPACE)throw new IllegalStateException("本空间已保存"+MAX_SAVED_PER_SPACE+"个未确认文档，请先确认或取消");
        long used=tasks.taskUsedBytes(tenant.tenant());
        if(used+size>MAX_SPACE_BYTES)throw new IllegalStateException("本空间原件已达 1 GiB 上限，请先清理未确认文档");
        long total=tasks.taskInstanceBytes();
        if(total+size>MAX_INSTANCE_BYTES)throw new IllegalStateException("平台原件已达 10 GiB 上限，请稍后重试");
    }
    public List<UUID> imageParts(TenantContext tenant,UUID task){
        return transactions.read(tenant,()->tasks.taskImageParts(tenant.tenant(),task));
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> context(TenantContext tenant,UUID task){
        return transactions.read(tenant,()->{
            var rows=tasks.taskContext(tenant.tenant(),task);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            String json=rows.getFirst();
            return (Map<String,Object>)com.example.freightaudit.Json.MAPPER.convertValue(
                com.example.freightaudit.Json.parse(json),Map.class);
        });
    }
    public void copySource(TenantContext tenant,UUID sourceDocument,OutputStream output){
        transactions.read(tenant,()->{
            var rows=tasks.taskSourceContent(tenant.tenant(),sourceDocument);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            byte[] content=(byte[])rows.getFirst().get("content");
            try{output.write(content);}catch(IOException e){throw new UncheckedIOException(e);}
            return null;
        });
    }
    public Receipt task(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var rows=tasks.taskFind(tenant.tenant(),id);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            return receipt(rows.getFirst());
        });
    }
    public List<Map<String,Object>> recent(TenantContext tenant,int limit){
        if(limit<1||limit>50)throw new IllegalArgumentException("任务分页范围无效");
        return transactions.read(tenant,()->tasks.taskRecent(tenant.tenant(),limit));
    }
    public boolean claim(TenantContext tenant,UUID id,String owner,int leaseSeconds){
        return transactions.write(tenant,()->tasks.taskClaim(owner,leaseSeconds,tenant.tenant(),id)==1);
    }
    public void progress(TenantContext tenant,UUID id,int done,int total){
        transactions.write(tenant,()->tasks.taskProgress(Math.max(0,done),Math.max(0,total),tenant.tenant(),id));
    }
    public void ready(TenantContext tenant,UUID id,UUID candidate,int pages,Map<String,String> metrics){
        transactions.write(tenant,()->tasks.taskReady(candidate,pages,write(metrics),tenant.tenant(),id));
    }
    public void fail(TenantContext tenant,UUID id,String reason,Map<String,String> metrics){
        transactions.write(tenant,()->tasks.taskFail(reason,write(metrics),tenant.tenant(),id));
    }
    public void completeCancel(TenantContext tenant,UUID id){
        transactions.write(tenant,()->tasks.taskCompleteCancel(tenant.tenant(),id));
    }
    /** Candidate, pages/blocks, task status and audit commit atomically. */
    public <T> T finish(TenantContext tenant,Supplier<T> action){
        return transactions.write(tenant,action);
    }
    public UUID sourceForCandidate(TenantContext tenant,UUID candidate){
        return transactions.read(tenant,()->{
            var rows=tasks.taskSourceForCandidate(tenant.tenant(),candidate);
            return rows.isEmpty()?null:rows.getFirst();
        });
    }
    public void cancel(TenantContext tenant,UUID id){
        transactions.write(tenant,()->{
            int changed=tasks.taskCancelQueued(tenant.actor(),tenant.tenant(),id);
            if(changed==0){
                changed=tasks.taskRequestCancelRunning(tenant.actor(),tenant.tenant(),id);
                if(changed==0)throw new IllegalArgumentException("只能取消排队中或处理中的上传任务");
            }
            event(tenant,"DOCUMENT_TASK_CANCEL",id,Map.of());
            return null;
        });
    }
    public boolean cancellationRequested(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var rows=tasks.taskCancellationRequested(tenant.tenant(),id);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    public byte[] sourceBytes(TenantContext tenant,UUID sourceDocument,long limit){
        return transactions.read(tenant,()->{
            var rows=tasks.taskSourceContent(tenant.tenant(),sourceDocument);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            byte[] content=(byte[])rows.getFirst().get("content");
            if(content.length>limit)throw new IllegalArgumentException("原件超过处理上限");
            return content;
        });
    }
    /** Runs outside tenant scope: only when the uploader lost membership before the task started. */
    public boolean cancelOutsideTenant(UUID task,String reason){
        return Boolean.TRUE.equals(tasks.taskCancelOutsideTenant(task,reason));
    }
    /** Worker queue polling and lease recovery (same functions as before). */
    public List<Map<String,Object>> queued(){return tasks.taskQueued();}
    public int recover(boolean force){
        Integer recovered=tasks.taskRecover(force);
        return recovered==null?0:recovered;
    }
    public List<Map<String,Object>> alertState(String space,UUID id){return tasks.taskAlertState(space,id);}
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        tasks.taskEvent(tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
    private static byte[] bytes(InputStream content){
        try{return content.readAllBytes();}
        catch(IOException e){throw new UncheckedIOException(e);}
    }
    private static Receipt receipt(Map<String,Object> row){
        return new Receipt((UUID)row.get("id"),(String)row.get("kind"),(String)row.get("status"),
            (String)row.get("sha256"),(String)row.get("filename"),(UUID)row.get("candidate_id"),
            (UUID)row.get("source_document_id"),(String)row.get("diagnostic"),
            ((Number)row.get("progress_done")).intValue(),((Number)row.get("progress_total")).intValue(),
            ((Number)row.get("attempts")).intValue());
    }
}
