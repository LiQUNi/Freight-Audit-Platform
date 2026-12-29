package com.example.freightaudit.document.domain;

import static com.example.freightaudit.document.Json.write;
import com.example.freightaudit.document.domain.mapper.BinaryContent;
import com.example.freightaudit.document.domain.mapper.BinaryStream;
import com.example.freightaudit.document.domain.mapper.DocumentRepositoryMapper;
import com.example.freightaudit.document.security.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.apache.ibatis.session.ResultHandler;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

/** 持久受理/解析任务。每个操作要求已验证租户；原件与任务在同一本地事务写入。 */
@Repository
public class DocumentRepository {
    public static final String PDF="CONTRACT_PDF",DOCX="CONTRACT_DOCX",IMAGE="CONTRACT_IMAGE",BILL_PDF="BILL_PDF",BILL_IMAGE="BILL_IMAGE";
    public static final int MAX_PENDING_PER_SPACE=3,MAX_BACKLOG=20,MAX_IMAGES=10,MAX_SAVED_PER_SPACE=100;
    public static final long MAX_SPACE_BYTES=1024L*1024*1024,MAX_INSTANCE_BYTES=10L*1024*1024*1024;
    private final DocumentRepositoryMapper queries;
    private final TenantScope scope;
    public DocumentRepository(DocumentRepositoryMapper queries,TenantScope scope){this.queries=queries;this.scope=scope;}

    public record Receipt(UUID id,String kind,String status,String sha256,String filename,UUID candidateId,
            UUID sourceDocumentId,String diagnostic,int progressDone,int progressTotal,int attempts,String handoffStatus) {}
    private static Receipt receipt(Map<String,Object> row){
        return new Receipt((UUID)row.get("id"),(String)row.get("kind"),(String)row.get("status"),
            (String)row.get("sha256"),(String)row.get("filename"),(UUID)row.get("candidate_id"),
            (UUID)row.get("source_document_id"),(String)row.get("diagnostic"),
            ((Number)row.get("progress_done")).intValue(),((Number)row.get("progress_total")).intValue(),
            ((Number)row.get("attempts")).intValue(),(String)row.get("handoff_status"));
    }

    public Receipt receive(TenantContext tenant,String kind,String sha256,String filename,String mediaType,long size,
            InputStream content,Map<String,Object> context) throws IOException {
        return scope.write(tenant,()->{
            var existing=queries.activeTasks(tenant.tenant(),kind,sha256);
            if(!existing.isEmpty())return receipt(existing.getFirst());
            int pending=queries.countPending(tenant.tenant());
            if(pending>=MAX_PENDING_PER_SPACE)throw DocumentApiException.queueFull("当前空间已有"+MAX_PENDING_PER_SPACE+"个文档在排队或处理，请等待完成后再上传");
            quota(tenant,size);
            int backlog=queries.documentBacklog();
            if(backlog>=MAX_BACKLOG)throw DocumentApiException.queueFull("平台文档处理队列已满，请稍后重试");
            String documentKind=documentKind(kind);
            UUID source=queries.sourceIds(tenant.tenant(),documentKind,sha256).stream().findFirst().orElse(null);
            if(source==null){
                source=UUID.randomUUID();
                queries.insertSourceDocumentWithContent(source,tenant.tenant(),documentKind,sha256,mediaType,filename,size,
                    tenant.actor(),new BinaryContent(content,size));
            }
            UUID id=UUID.randomUUID();
            queries.insertTask(id,tenant.tenant(),kind,sha256,filename,mediaType,size,source,tenant.actor(),
                tenant.organizationRole(),write(context));
            event(tenant,"DOCUMENT_TASK_QUEUED",id,Map.of("kind",kind,"bytes",size));
            return new Receipt(id,kind,"QUEUED",sha256,filename,null,source,"",0,0,0,"PENDING");
        });
    }
    /**
     * V3-04-D：审计关系/账单表原件（CSV/XLSX）只登记不可变原件，不创建解析任务。
     * 同一空间同类型同内容复用原件 id；原件字节由 document 独占保存。
     */
    public UUID storeOriginal(TenantContext tenant,String kind,String sha256,String filename,String mediaType,
            long size,Path content) throws IOException {
        if(!Set.of("WAREHOUSE","INVOICE").contains(kind))throw DocumentApiException.validation("原件类型不受支持");
        return scope.write(tenant,()->{
            var existing=queries.sourceIds(tenant.tenant(),kind,sha256);
            if(!existing.isEmpty())return existing.getFirst();
            quota(tenant,size);
            UUID source=UUID.randomUUID();
            try(var input=Files.newInputStream(content)){
                queries.insertSourceDocumentWithContent(source,tenant.tenant(),kind,sha256,mediaType,filename,size,
                    tenant.actor(),new BinaryContent(input,size));
            }catch(IOException failure){throw new UncheckedIOException(failure);}
            event(tenant,"DATASET_ORIGINAL_STORED",source,Map.of("kind",kind,"bytes",size));
            return source;
        });
    }

    /** 有序图片组：每张为独立不可变原件，组身份由 kind 与各件 sha/文件名派生。 */
    public record Part(String filename,String mediaType,long size,String sha256,Path content) {}
    public Receipt receiveImages(TenantContext tenant,String kind,String groupSha256,List<Part> parts,Map<String,Object> context) throws IOException {
        if(parts.isEmpty()||parts.size()>MAX_IMAGES)throw DocumentApiException.validation("一次上传1至10张图片");
        return scope.write(tenant,()->{
            var existing=queries.activeTasks(tenant.tenant(),kind,groupSha256);
            if(!existing.isEmpty())return receipt(existing.getFirst());
            int pending=queries.countPending(tenant.tenant());
            if(pending>=MAX_PENDING_PER_SPACE)throw DocumentApiException.queueFull("当前空间已有"+MAX_PENDING_PER_SPACE+"个文档在排队或处理，请等待完成后再上传");
            quota(tenant,parts.stream().mapToLong(Part::size).sum());
            int backlog=queries.documentBacklog();
            if(backlog>=MAX_BACKLOG)throw DocumentApiException.queueFull("平台文档处理队列已满，请稍后重试");
            String documentKind=documentKind(kind);
            var sources=new ArrayList<UUID>();
            long total=0;
            for(var part:parts){
                total+=part.size();
                UUID source=queries.sourceIds(tenant.tenant(),documentKind,part.sha256()).stream().findFirst().orElse(null);
                if(source==null){
                    source=UUID.randomUUID();
                    try(var input=Files.newInputStream(part.content())){
                        queries.insertSourceDocumentWithContent(source,tenant.tenant(),documentKind,part.sha256(),
                            part.mediaType(),part.filename(),part.size(),tenant.actor(),new BinaryContent(input,part.size()));
                    }catch(IOException failure){throw new UncheckedIOException(failure);}
                }
                sources.add(source);
            }
            UUID id=UUID.randomUUID();
            queries.insertTask(id,tenant.tenant(),kind,groupSha256,
                parts.getFirst().filename()+(parts.size()>1?" 等"+parts.size()+"张":""),
                "image/png",total,sources.getFirst(),tenant.actor(),tenant.organizationRole(),write(context));
            for(int index=0;index<sources.size();index++)
                queries.insertTaskImage(tenant.tenant(),id,index+1,sources.get(index));
            event(tenant,"DOCUMENT_TASK_QUEUED",id,Map.of("kind",kind,"bytes",total,"images",parts.size()));
            return new Receipt(id,kind,"QUEUED",groupSha256,parts.getFirst().filename(),null,sources.getFirst(),"",0,0,0,"PENDING");
        });
    }
    private static String documentKind(String kind){return kind.startsWith("BILL_")?"INVOICE":"CONTRACT";}
    private void quota(TenantContext tenant,long size){
        int saved=queries.countSaved(tenant.tenant());
        if(saved>=MAX_SAVED_PER_SPACE)throw DocumentApiException.fileLimit("本空间已保存"+MAX_SAVED_PER_SPACE+"个未确认文档，请先确认或取消");
        long used=queries.sumSourceBytes(tenant.tenant());
        if(used+size>MAX_SPACE_BYTES)throw DocumentApiException.fileLimit("本空间原件已达 1 GiB 上限，请先清理未确认文档");
        long total=queries.instanceDocumentBytes();
        if(total+size>MAX_INSTANCE_BYTES)throw DocumentApiException.fileLimit("平台原件已达 10 GiB 上限，请稍后重试");
    }
    public List<UUID> imageParts(TenantContext tenant,UUID task){
        return scope.read(tenant,()->queries.imageParts(tenant.tenant(),task));
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> context(TenantContext tenant,UUID task){
        return scope.read(tenant,()->{
            String json=queries.taskContext(tenant.tenant(),task);
            if(json==null)throw new EmptyResultDataAccessException(1);
            return (Map<String,Object>)com.example.freightaudit.document.Json.MAPPER.convertValue(
                com.example.freightaudit.document.Json.parse(json),Map.class);
        });
    }
    public void copySource(TenantContext tenant,UUID sourceDocument,OutputStream output){
        scope.read(tenant,()->{
            copyStream(handler->queries.streamSourceContent(tenant.tenant(),sourceDocument,handler),output,"原件不存在");
            return null;
        });
    }
    public Receipt task(TenantContext tenant,UUID id){
        var row=scope.read(tenant,()->queries.findTask(tenant.tenant(),id));
        if(row==null)throw DocumentApiException.notFound("文档任务不存在或无权访问");
        return receipt(row);
    }
    /** 候选、页/块证据、任务状态与交接待发在同一本地事务提交。 */
    public <T> T finish(TenantContext tenant,Supplier<T> action){return scope.write(tenant,action);}
    /** 交接待发事件：与候选同事务写入，发布由后续批次接续；重复完成不会产生第二份。 */
    public void handoffPending(TenantContext tenant,UUID task,UUID candidate,Object payload){
        queries.insertOutbox(UUID.randomUUID(),tenant.tenant(),task,write(payload));
    }
    /** 同步提取候选的交接事件：与候选同事务写入，发布由调用方即时触发或发布器重试。 */
    public UUID candidateHandoffPending(TenantContext tenant,UUID candidate,Object payload){
        UUID eventId=UUID.randomUUID();
        queries.insertOutbox(eventId,tenant.tenant(),candidate,write(payload));
        return eventId;
    }
    public record Original(UUID id,String mediaType,String filename,long byteSize,boolean candidateBytes) {}
    private static Original original(Map<String,Object> row,boolean candidateBytes){
        return new Original((UUID)row.get("id"),(String)row.get("media_type"),(String)row.get("filename"),
            ((Number)row.get("byte_size")).longValue(),candidateBytes);
    }
    public Original candidateOriginal(TenantContext tenant,UUID candidate){
        return scope.read(tenant,()->{
            var row=queries.candidateOriginal(tenant.tenant(),candidate);
            if(row==null){
                var sync=queries.candidateOriginalSync(tenant.tenant(),candidate);
                if(sync!=null)return original(sync,true);
                throw DocumentApiException.notFound("候选原件不存在或无权访问");
            }
            return original(row,false);
        });
    }
    /** 同步提取的原件字节保存在候选上（与既有“跨旧表字节回落”一致），按候选流式读取。 */
    public void copyCandidateSource(TenantContext tenant,UUID candidate,OutputStream output){
        scope.read(tenant,()->{
            copyStream(handler->queries.streamCandidateSource(tenant.tenant(),candidate,handler),output,"候选原件不存在");
            return null;
        });
    }
    public byte[] candidateSourceBytes(TenantContext tenant,UUID candidate,long limit){
        var output=new ByteArrayOutputStream();
        copyCandidateSource(tenant,candidate,output);
        if(output.size()>limit)throw DocumentApiException.fileLimit("原件超过处理上限");
        return output.toByteArray();
    }
    private void requireCandidate(TenantContext tenant,UUID candidate){
        if(queries.candidateExists(tenant.tenant(),candidate)==null)
            throw DocumentApiException.notFound("候选不存在或无权访问");
    }
    public List<Map<String,Object>> pages(TenantContext tenant,UUID candidate){
        return scope.read(tenant,()->{
            requireCandidate(tenant,candidate);
            return queries.pages(tenant.tenant(),candidate);
        });
    }
    public List<Map<String,Object>> blocks(TenantContext tenant,UUID candidate){
        return scope.read(tenant,()->{
            requireCandidate(tenant,candidate);
            return queries.blocks(tenant.tenant(),candidate);
        });
    }
    public void pageImage(TenantContext tenant,UUID candidate,int page,OutputStream output){
        scope.read(tenant,()->{
            requireCandidate(tenant,candidate);
            copyStream(handler->queries.streamPageImage(tenant.tenant(),candidate,page,handler),output,"页图不存在");
            return null;
        });
    }
    public void blockImage(TenantContext tenant,UUID candidate,int block,OutputStream output){
        scope.read(tenant,()->{
            requireCandidate(tenant,candidate);
            copyStream(handler->queries.streamBlockImage(tenant.tenant(),candidate,block,handler),output,"段落图不存在");
            return null;
        });
    }
    public List<Map<String,Object>> recent(TenantContext tenant,int limit){
        if(limit<1||limit>50)throw DocumentApiException.validation("任务分页范围无效");
        return scope.read(tenant,()->queries.recent(tenant.tenant(),limit));
    }
    /** 多进程领取：只有把 QUEUED 条件更新为 RUNNING 的一个执行者获得租约。 */
    public boolean claim(TenantContext tenant,UUID id,String owner,int leaseSeconds){
        return scope.write(tenant,()->queries.claim(owner,leaseSeconds,tenant.tenant(),id)==1);
    }
    /** 写入都带租约所有者：租约过期被他人接管后，旧执行者的写入必须失败而不是覆盖。 */
    public boolean progress(TenantContext tenant,UUID id,String lease,int done,int total){
        return scope.write(tenant,()->queries.progress(Math.max(0,done),Math.max(0,total),tenant.tenant(),id,lease)==1);
    }
    /** 解析完成：候选、任务状态与交接待发在同一本地事务提交。 */
    public boolean ready(TenantContext tenant,UUID id,String lease,UUID candidate,int pages,Map<String,String> metrics){
        return scope.write(tenant,()->queries.ready(candidate,pages,write(metrics),tenant.tenant(),id,lease)==1);
    }
    public boolean fail(TenantContext tenant,UUID id,String lease,String reason,Map<String,String> metrics){
        return scope.write(tenant,()->queries.fail(reason,write(metrics),tenant.tenant(),id,lease)==1);
    }
    public boolean completeCancel(TenantContext tenant,UUID id,String lease){
        return scope.write(tenant,()->queries.completeCancel(tenant.tenant(),id,lease)==1);
    }
    public void cancelling(TenantContext tenant,UUID id,String reason){
        scope.write(tenant,()->queries.cancelling(reason,tenant.tenant(),id));
    }
    public UUID sourceForCandidate(TenantContext tenant,UUID candidate){
        return scope.read(tenant,()->queries.sourceForCandidate(tenant.tenant(),candidate));
    }
    public void cancel(TenantContext tenant,UUID id){
        scope.write(tenant,()->{
            String status=queries.taskStatus(tenant.tenant(),id);
            if(status==null)throw DocumentApiException.notFound("文档任务不存在或无权访问");
            int changed=queries.cancelQueued(tenant.actor(),tenant.tenant(),id);
            if(changed==0){
                changed=queries.requestCancel(tenant.actor(),tenant.tenant(),id);
                if(changed==0)throw DocumentApiException.validation("只能取消排队中或处理中的上传任务");
            }
            event(tenant,"DOCUMENT_TASK_CANCEL",id,Map.of());
            return null;
        });
    }
    public boolean cancellationRequested(TenantContext tenant,UUID id){
        Boolean flag=scope.read(tenant,()->queries.cancelRequested(tenant.tenant(),id));
        return Boolean.TRUE.equals(flag);
    }
    public byte[] sourceBytes(TenantContext tenant,UUID sourceDocument,long limit){
        return scope.read(tenant,()->{
            var output=new ByteArrayOutputStream();
            boolean[] found={false},exceeded={false};
            IOException[] failure={null};
            queries.streamSourceBytes(tenant.tenant(),sourceDocument,context->{
                found[0]=true;
                try(var input=context.getResultObject().getValue()){
                    byte[] buffer=new byte[64*1024];long total=0;int read;
                    while((read=input.read(buffer))>0){
                        total+=read;if(total>limit){exceeded[0]=true;break;}
                        output.write(buffer,0,read);
                    }
                }catch(IOException error){failure[0]=error;}
            });
            if(failure[0]!=null)throw new UncheckedIOException(failure[0]);
            if(!found[0])throw DocumentApiException.notFound("原件不存在");
            if(exceeded[0])throw DocumentApiException.fileLimit("原件超过处理上限");
            return output.toByteArray();
        });
    }
    /** 仅当上传者已失去空间权限时使用；不模拟该账号。 */
    public boolean cancelOutsideTenant(UUID task,String reason){
        return Boolean.TRUE.equals(queries.cancelOutsideTenant(task,reason));
    }
    public int recover(boolean force){return queries.recover(force);}
    public List<Map<String,Object>> handoffQueue(int limit){return queries.handoffQueue(limit);}
    public void event(TenantContext tenant,String action,UUID id,Object detail){
        queries.insertEvent(tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
    private static void copyStream(Consumer<ResultHandler<BinaryStream>> query,OutputStream output,String missing){
        boolean[] found={false};
        IOException[] failure={null};
        query.accept(context->{
            found[0]=true;
            try(var input=context.getResultObject().getValue()){input.transferTo(output);}
            catch(IOException error){failure[0]=error;}
        });
        if(failure[0]!=null)throw new UncheckedIOException(failure[0]);
        if(!found[0])throw DocumentApiException.notFound(missing);
    }
}
