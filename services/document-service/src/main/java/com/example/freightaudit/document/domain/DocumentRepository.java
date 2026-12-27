package com.example.freightaudit.document.domain;

import static com.example.freightaudit.document.Json.write;
import com.example.freightaudit.document.security.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 持久受理/解析任务。每个操作要求已验证租户；原件与任务在同一本地事务写入。 */
@Repository
public class DocumentRepository {
    public static final String PDF="CONTRACT_PDF",DOCX="CONTRACT_DOCX",IMAGE="CONTRACT_IMAGE",BILL_PDF="BILL_PDF",BILL_IMAGE="BILL_IMAGE";
    public static final int MAX_PENDING_PER_SPACE=3,MAX_BACKLOG=20,MAX_IMAGES=10,MAX_SAVED_PER_SPACE=100;
    public static final long MAX_SPACE_BYTES=1024L*1024*1024,MAX_INSTANCE_BYTES=10L*1024*1024*1024;
    private final JdbcTemplate jdbc;
    private final TenantScope scope;
    public DocumentRepository(JdbcTemplate jdbc,TenantScope scope){this.jdbc=jdbc;this.scope=scope;}

    public record Receipt(UUID id,String kind,String status,String sha256,String filename,UUID candidateId,
            UUID sourceDocumentId,String diagnostic,int progressDone,int progressTotal,int attempts,String handoffStatus) {}
    private static final org.springframework.jdbc.core.RowMapper<Receipt> RECEIPT=(rows,index)->new Receipt(
        rows.getObject("id",UUID.class),rows.getString("kind"),rows.getString("status"),rows.getString("sha256"),
        rows.getString("filename"),rows.getObject("candidate_id",UUID.class),rows.getObject("source_document_id",UUID.class),
        rows.getString("diagnostic"),rows.getInt("progress_done"),rows.getInt("progress_total"),rows.getInt("attempts"),
        rows.getString("handoff_status"));

    public Receipt receive(TenantContext tenant,String kind,String sha256,String filename,String mediaType,long size,
            InputStream content,Map<String,Object> context) throws IOException {
        return scope.write(tenant,()->{
            var existing=jdbc.query("select * from document_task where space=? and kind=? and sha256=? and status in ('QUEUED','RUNNING','READY')",
                RECEIPT,tenant.tenant(),kind,sha256);
            if(!existing.isEmpty())return existing.getFirst();
            int pending=jdbc.queryForObject("select count(*) from document_task where space=? and status in ('QUEUED','RUNNING')",Integer.class,tenant.tenant());
            if(pending>=MAX_PENDING_PER_SPACE)throw DocumentApiException.queueFull("当前空间已有"+MAX_PENDING_PER_SPACE+"个文档在排队或处理，请等待完成后再上传");
            quota(tenant,size);
            int backlog=jdbc.queryForObject("select document_backlog()",Integer.class);
            if(backlog>=MAX_BACKLOG)throw DocumentApiException.queueFull("平台文档处理队列已满，请稍后重试");
            String documentKind=documentKind(kind);
            UUID source=jdbc.query("select id from source_document where space=? and kind=? and sha256=? and content is not null",
                (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),documentKind,sha256).stream().findFirst().orElse(null);
            if(source==null){
                source=UUID.randomUUID();UUID document=source;
                jdbc.update(connection->{
                    var statement=connection.prepareStatement("insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,?,?,?,?,?,?,?)");
                    statement.setObject(1,document);statement.setString(2,tenant.tenant());statement.setString(3,documentKind);statement.setString(4,sha256);
                    statement.setString(5,mediaType);statement.setString(6,filename);statement.setLong(7,size);
                    statement.setString(8,tenant.actor());statement.setBinaryStream(9,content,size);return statement;
                });
            }
            UUID id=UUID.randomUUID();
            jdbc.update("insert into document_task(id,space,kind,sha256,filename,media_type,byte_size,source_document_id,created_by,created_role,context) values(?,?,?,?,?,?,?,?,?,?,?::jsonb)",
                id,tenant.tenant(),kind,sha256,filename,mediaType,size,source,tenant.actor(),tenant.organizationRole(),write(context));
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
            var existing=jdbc.query("select id from source_document where space=? and kind=? and sha256=? and content is not null",
                (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),kind,sha256);
            if(!existing.isEmpty())return existing.getFirst();
            quota(tenant,size);
            UUID source=UUID.randomUUID();
            jdbc.update(connection->{
                var statement=connection.prepareStatement("insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,?,?,?,?,?,?,?)");
                statement.setObject(1,source);statement.setString(2,tenant.tenant());statement.setString(3,kind);statement.setString(4,sha256);
                statement.setString(5,mediaType);statement.setString(6,filename);statement.setLong(7,size);
                statement.setString(8,tenant.actor());
                try{statement.setBinaryStream(9,Files.newInputStream(content),size);}
                catch(IOException failure){throw new UncheckedIOException(failure);}
                return statement;
            });
            event(tenant,"DATASET_ORIGINAL_STORED",source,Map.of("kind",kind,"bytes",size));
            return source;
        });
    }

    /** 有序图片组：每张为独立不可变原件，组身份由 kind 与各件 sha/文件名派生。 */
    public record Part(String filename,String mediaType,long size,String sha256,Path content) {}    public Receipt receiveImages(TenantContext tenant,String kind,String groupSha256,List<Part> parts,Map<String,Object> context) throws IOException {
        if(parts.isEmpty()||parts.size()>MAX_IMAGES)throw DocumentApiException.validation("一次上传1至10张图片");
        return scope.write(tenant,()->{
            var existing=jdbc.query("select * from document_task where space=? and kind=? and sha256=? and status in ('QUEUED','RUNNING','READY')",
                RECEIPT,tenant.tenant(),kind,groupSha256);
            if(!existing.isEmpty())return existing.getFirst();
            int pending=jdbc.queryForObject("select count(*) from document_task where space=? and status in ('QUEUED','RUNNING')",Integer.class,tenant.tenant());
            if(pending>=MAX_PENDING_PER_SPACE)throw DocumentApiException.queueFull("当前空间已有"+MAX_PENDING_PER_SPACE+"个文档在排队或处理，请等待完成后再上传");
            quota(tenant,parts.stream().mapToLong(Part::size).sum());
            int backlog=jdbc.queryForObject("select document_backlog()",Integer.class);
            if(backlog>=MAX_BACKLOG)throw DocumentApiException.queueFull("平台文档处理队列已满，请稍后重试");
            String documentKind=documentKind(kind);
            var sources=new ArrayList<UUID>();
            long total=0;
            for(var part:parts){
                total+=part.size();
                UUID source=jdbc.query("select id from source_document where space=? and kind=? and sha256=? and content is not null",
                    (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),documentKind,part.sha256()).stream().findFirst().orElse(null);
                if(source==null){
                    source=UUID.randomUUID();UUID document=source;
                    jdbc.update(connection->{
                        var statement=connection.prepareStatement("insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,content) values(?,?,?,?,?,?,?,?,?)");
                        statement.setObject(1,document);statement.setString(2,tenant.tenant());statement.setString(3,documentKind);statement.setString(4,part.sha256());
                        statement.setString(5,part.mediaType());statement.setString(6,part.filename());statement.setLong(7,part.size());
                        statement.setString(8,tenant.actor());
                        try{statement.setBinaryStream(9,Files.newInputStream(part.content()),part.size());}
                        catch(IOException failure){throw new UncheckedIOException(failure);}
                        return statement;
                    });
                }
                sources.add(source);
            }
            UUID id=UUID.randomUUID();
            jdbc.update("insert into document_task(id,space,kind,sha256,filename,media_type,byte_size,source_document_id,created_by,created_role,context) values(?,?,?,?,?,?,?,?,?,?,?::jsonb)",
                id,tenant.tenant(),kind,groupSha256,parts.getFirst().filename()+(parts.size()>1?" 等"+parts.size()+"张":""),
                "image/png",total,sources.getFirst(),tenant.actor(),tenant.organizationRole(),write(context));
            for(int index=0;index<sources.size();index++)
                jdbc.update("insert into document_task_image(space,task_id,ordinal,source_document_id) values(?,?,?,?)",
                    tenant.tenant(),id,index+1,sources.get(index));
            event(tenant,"DOCUMENT_TASK_QUEUED",id,Map.of("kind",kind,"bytes",total,"images",parts.size()));
            return new Receipt(id,kind,"QUEUED",groupSha256,parts.getFirst().filename(),null,sources.getFirst(),"",0,0,0,"PENDING");
        });
    }
    private static String documentKind(String kind){return kind.startsWith("BILL_")?"INVOICE":"CONTRACT";}
    private void quota(TenantContext tenant,long size){
        int saved=jdbc.queryForObject("select count(*) from document_task where space=? and status in ('QUEUED','RUNNING','READY')",
            Integer.class,tenant.tenant());
        if(saved>=MAX_SAVED_PER_SPACE)throw DocumentApiException.fileLimit("本空间已保存"+MAX_SAVED_PER_SPACE+"个未确认文档，请先确认或取消");
        long used=jdbc.queryForObject("select coalesce(sum(byte_size),0) from source_document where space=?",Long.class,tenant.tenant());
        if(used+size>MAX_SPACE_BYTES)throw DocumentApiException.fileLimit("本空间原件已达 1 GiB 上限，请先清理未确认文档");
        long total=jdbc.queryForObject("select instance_document_bytes()",Long.class);
        if(total+size>MAX_INSTANCE_BYTES)throw DocumentApiException.fileLimit("平台原件已达 10 GiB 上限，请稍后重试");
    }
    public List<UUID> imageParts(TenantContext tenant,UUID task){
        return scope.read(tenant,()->jdbc.query("select source_document_id from document_task_image where space=? and task_id=? order by ordinal",
            (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),task));
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> context(TenantContext tenant,UUID task){
        return scope.read(tenant,()->{
            String json=jdbc.queryForObject("select context::text from document_task where space=? and id=?",String.class,tenant.tenant(),task);
            return (Map<String,Object>)com.example.freightaudit.document.Json.MAPPER.convertValue(
                com.example.freightaudit.document.Json.parse(json),Map.class);
        });
    }
    public void copySource(TenantContext tenant,UUID sourceDocument,OutputStream output){
        scope.read(tenant,()->jdbc.query("select content from source_document where space=? and id=? and content is not null",rows->{
            if(!rows.next())throw DocumentApiException.notFound("原件不存在");
            try(var input=rows.getBinaryStream(1)){input.transferTo(output);}catch(IOException failure){throw new UncheckedIOException(failure);}
            return null;
        },tenant.tenant(),sourceDocument));
    }
    public Receipt task(TenantContext tenant,UUID id){
        var rows=scope.read(tenant,()->jdbc.query("select * from document_task where space=? and id=?",RECEIPT,tenant.tenant(),id));
        if(rows.isEmpty())throw DocumentApiException.notFound("文档任务不存在或无权访问");
        return rows.getFirst();
    }
    /** 候选、页/块证据、任务状态与交接待发在同一本地事务提交。 */
    public <T> T finish(TenantContext tenant,Supplier<T> action){return scope.write(tenant,action);}
    /** 交接待发事件：与候选同事务写入，发布由后续批次接续；重复完成不会产生第二份。 */
    public void handoffPending(TenantContext tenant,UUID task,UUID candidate,Object payload){
        jdbc.update("""
            insert into document_outbox(event_id,space,event_type,aggregate_id,aggregate_version,payload)
            values(?,?,'ExtractionReady',?,1,?::jsonb)
            """,UUID.randomUUID(),tenant.tenant(),task,write(payload));
    }
    /** 同步提取候选的交接事件：与候选同事务写入，发布由调用方即时触发或发布器重试。 */
    public UUID candidateHandoffPending(TenantContext tenant,UUID candidate,Object payload){
        UUID eventId=UUID.randomUUID();
        jdbc.update("""
            insert into document_outbox(event_id,space,event_type,aggregate_id,aggregate_version,payload)
            values(?,?,'ExtractionReady',?,1,?::jsonb)
            """,eventId,tenant.tenant(),candidate,write(payload));
        return eventId;
    }
    public record Original(UUID id,String mediaType,String filename,long byteSize,boolean candidateBytes) {}
    public Original candidateOriginal(TenantContext tenant,UUID candidate){
        return scope.read(tenant,()->{
            var rows=jdbc.query("""
                select s.id,s.media_type,s.filename,s.byte_size from document_task t
                 join source_document s on s.space=t.space and s.id=t.source_document_id
                 where t.space=? and t.candidate_id=? order by t.created_at desc limit 1
                """,(rows2,index)->new Original(rows2.getObject(1,UUID.class),rows2.getString(2),
                    rows2.getString(3),rows2.getLong(4),false),tenant.tenant(),candidate);
            if(rows.isEmpty()){
                var sync=jdbc.query("""
                    select s.id,s.media_type,s.filename,s.byte_size from source_document s
                     where s.space=? and s.candidate_id=? and s.candidate_id is not null order by s.created_at desc limit 1
                    """,(rows2,index)->new Original(rows2.getObject(1,UUID.class),rows2.getString(2),
                        rows2.getString(3),rows2.getLong(4),true),tenant.tenant(),candidate);
                if(!sync.isEmpty())return sync.getFirst();
                throw DocumentApiException.notFound("候选原件不存在或无权访问");
            }
            return rows.getFirst();
        });
    }
    /** 同步提取的原件字节保存在候选上（与既有“跨旧表字节回落”一致），按候选流式读取。 */
    public void copyCandidateSource(TenantContext tenant,UUID candidate,OutputStream output){
        scope.read(tenant,()->jdbc.query("select source_bytes from tariff_candidate where space=? and id=? and source_bytes is not null",rows->{
            if(!rows.next())throw DocumentApiException.notFound("候选原件不存在");
            try(var input=rows.getBinaryStream(1)){input.transferTo(output);}catch(IOException failure){throw new UncheckedIOException(failure);}
            return null;
        },tenant.tenant(),candidate));
    }
    public byte[] candidateSourceBytes(TenantContext tenant,UUID candidate,long limit){
        var output=new ByteArrayOutputStream();
        copyCandidateSource(tenant,candidate,output);
        if(output.size()>limit)throw DocumentApiException.fileLimit("原件超过处理上限");
        return output.toByteArray();
    }
    private void requireCandidate(TenantContext tenant,UUID candidate){
        if(jdbc.query("select 1 from tariff_candidate where space=? and id=?",(rows,index)->rows.getInt(1),tenant.tenant(),candidate).isEmpty())
            throw DocumentApiException.notFound("候选不存在或无权访问");
    }
    public List<Map<String,Object>> pages(TenantContext tenant,UUID candidate){
        return scope.read(tenant,()->{
            requireCandidate(tenant,candidate);
            return jdbc.queryForList("""
                select page_number,width,height,method,text_content,anchors::text as anchors
                from tariff_candidate_page where space=? and candidate_id=? order by page_number
                """,tenant.tenant(),candidate);
        });
    }
    public List<Map<String,Object>> blocks(TenantContext tenant,UUID candidate){
        return scope.read(tenant,()->{
            requireCandidate(tenant,candidate);
            return jdbc.queryForList("""
                select block_number,kind,label,text_content,anchors::text as anchors,width,height,(image is not null) as has_image
                from tariff_candidate_block where space=? and candidate_id=? order by block_number
                """,tenant.tenant(),candidate);
        });
    }
    public void pageImage(TenantContext tenant,UUID candidate,int page,OutputStream output){
        scope.read(tenant,()->{
            requireCandidate(tenant,candidate);
            return jdbc.query("select image from tariff_candidate_page where space=? and candidate_id=? and page_number=?",
                (rows,index)->{
                    if(!rows.next())throw DocumentApiException.notFound("页图不存在");
                    try(var stream=rows.getBinaryStream(1)){stream.transferTo(output);}
                    catch(IOException failure){throw new UncheckedIOException(failure);}
                    return null;
                },tenant.tenant(),candidate,page);
        });
    }
    public void blockImage(TenantContext tenant,UUID candidate,int block,OutputStream output){
        scope.read(tenant,()->{
            requireCandidate(tenant,candidate);
            return jdbc.query("select image from tariff_candidate_block where space=? and candidate_id=? and block_number=? and image is not null",
                (rows,index)->{
                    if(!rows.next())throw DocumentApiException.notFound("段落图不存在");
                    try(var stream=rows.getBinaryStream(1)){stream.transferTo(output);}
                    catch(IOException failure){throw new UncheckedIOException(failure);}
                    return null;
                },tenant.tenant(),candidate,block);
        });
    }
    public List<Map<String,Object>> recent(TenantContext tenant,int limit){
        if(limit<1||limit>50)throw DocumentApiException.validation("任务分页范围无效");
        return scope.read(tenant,()->jdbc.queryForList("""
            select id,kind,status,filename,byte_size,progress_done,progress_total,diagnostic,candidate_id,created_at,started_at,finished_at,attempts,handoff_status
            from document_task where space=? order by created_at desc,id limit ?
            """,tenant.tenant(),limit));
    }
    /** 多进程领取：只有把 QUEUED 条件更新为 RUNNING 的一个执行者获得租约。 */
    public boolean claim(TenantContext tenant,UUID id,String owner,int leaseSeconds){
        return scope.write(tenant,()->jdbc.update("""
            update document_task set status='RUNNING',started_at=coalesce(started_at,now()),attempts=attempts+1,
             lease_owner=?,lease_expires_at=now()+(?*interval '1 second')
            where space=? and id=? and status='QUEUED' and not cancel_requested
            """,owner,leaseSeconds,tenant.tenant(),id)==1);
    }
    /** 写入都带租约所有者：租约过期被他人接管后，旧执行者的写入必须失败而不是覆盖。 */
    public boolean progress(TenantContext tenant,UUID id,String lease,int done,int total){
        return scope.write(tenant,()->jdbc.update("""
            update document_task set progress_done=?,progress_total=?
            where space=? and id=? and status='RUNNING' and lease_owner=?
            """,Math.max(0,done),Math.max(0,total),tenant.tenant(),id,lease)==1);
    }
    /** 解析完成：候选、任务状态与交接待发在同一本地事务提交。 */
    public boolean ready(TenantContext tenant,UUID id,String lease,UUID candidate,int pages,Map<String,String> metrics){
        return scope.write(tenant,()->jdbc.update("""
            update document_task set status='READY',candidate_id=?,progress_done=?,progress_total=?,metrics=?::jsonb,
             finished_at=now(),lease_owner=null,lease_expires_at=null,diagnostic='',
             handoff_status='PENDING',handoff_error=''
            where space=? and id=? and status='RUNNING' and lease_owner=? and not cancel_requested
            """,candidate,pages,pages,write(metrics),tenant.tenant(),id,lease)==1);
    }
    public boolean fail(TenantContext tenant,UUID id,String lease,String reason,Map<String,String> metrics){
        return scope.write(tenant,()->jdbc.update("""
            update document_task set status='FAILED',diagnostic=?,metrics=?::jsonb,finished_at=now(),
             lease_owner=null,lease_expires_at=null
            where space=? and id=? and status='RUNNING' and lease_owner=?
            """,reason,write(metrics),tenant.tenant(),id,lease)==1);
    }
    public boolean completeCancel(TenantContext tenant,UUID id,String lease){
        return scope.write(tenant,()->jdbc.update("""
            update document_task set status='CANCELLED',finished_at=now(),cancelled_at=coalesce(cancelled_at,now()),
             lease_owner=null,lease_expires_at=null
            where space=? and id=? and status='RUNNING' and lease_owner=?
            """,tenant.tenant(),id,lease)==1);
    }
    public void cancelling(TenantContext tenant,UUID id,String reason){
        scope.write(tenant,()->jdbc.update("""
            update document_task set status='CANCELLED',finished_at=now(),cancelled_at=coalesce(cancelled_at,now()),
             diagnostic=?,lease_owner=null,lease_expires_at=null
            where space=? and id=? and status in ('QUEUED','RUNNING')
            """,reason,tenant.tenant(),id));
    }
    public UUID sourceForCandidate(TenantContext tenant,UUID candidate){
        var rows=scope.read(tenant,()->jdbc.query("select source_document_id from document_task where space=? and candidate_id=? order by created_at desc limit 1",
            (rows2,index)->rows2.getObject(1,UUID.class),tenant.tenant(),candidate));
        return rows.isEmpty()?null:rows.getFirst();
    }
    public void cancel(TenantContext tenant,UUID id){
        scope.write(tenant,()->{
            var rows=jdbc.query("select status from document_task where space=? and id=?",(rows2,index)->rows2.getString(1),tenant.tenant(),id);
            if(rows.isEmpty())throw DocumentApiException.notFound("文档任务不存在或无权访问");
            int changed=jdbc.update("update document_task set status='CANCELLED',finished_at=now(),cancelled_by=?,cancelled_at=now() where space=? and id=? and status='QUEUED'",
                tenant.actor(),tenant.tenant(),id);
            if(changed==0){
                changed=jdbc.update("update document_task set cancel_requested=true,cancelled_by=? where space=? and id=? and status='RUNNING'",tenant.actor(),tenant.tenant(),id);
                if(changed==0)throw DocumentApiException.validation("只能取消排队中或处理中的上传任务");
            }
            event(tenant,"DOCUMENT_TASK_CANCEL",id,Map.of());
            return null;
        });
    }
    public boolean cancellationRequested(TenantContext tenant,UUID id){
        var rows=scope.read(tenant,()->jdbc.query("select cancel_requested from document_task where space=? and id=?",
            (rows2,index)->rows2.getBoolean(1),tenant.tenant(),id));
        return !rows.isEmpty()&&Boolean.TRUE.equals(rows.getFirst());
    }
    public byte[] sourceBytes(TenantContext tenant,UUID sourceDocument,long limit){
        return scope.read(tenant,()->jdbc.query("select content from source_document where space=? and id=? and content is not null",rows->{
            if(!rows.next())throw DocumentApiException.notFound("原件不存在");
            try(var input=rows.getBinaryStream(1)){
                var output=new ByteArrayOutputStream();
                byte[] buffer=new byte[64*1024];long total=0;int read;
                while((read=input.read(buffer))>0){
                    total+=read;if(total>limit)throw DocumentApiException.fileLimit("原件超过处理上限");
                    output.write(buffer,0,read);
                }
                return output.toByteArray();
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        },tenant.tenant(),sourceDocument));
    }
    /** 仅当上传者已失去空间权限时使用；不模拟该账号。 */
    public boolean cancelOutsideTenant(UUID task,String reason){
        return Boolean.TRUE.equals(jdbc.queryForObject("select cancel_document_task(?,?)",Boolean.class,task,reason));
    }
    public int recover(boolean force){return jdbc.queryForObject("select recover_document_tasks(?)",Integer.class,force);}
    public List<Map<String,Object>> handoffQueue(int limit){
        return jdbc.queryForList("select id,space from document_handoff_queue(?)",limit);
    }
    public void event(TenantContext tenant,String action,UUID id,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
}
