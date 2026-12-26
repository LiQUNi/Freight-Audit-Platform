package com.example.freightaudit.contract;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.security.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Persistent receipt/parse task storage. Every operation requires a verified tenant. */
@Repository
public class DocumentTaskRepository {
    public static final String PDF="CONTRACT_PDF",DOCX="CONTRACT_DOCX",IMAGE="CONTRACT_IMAGE",BILL_PDF="BILL_PDF",BILL_IMAGE="BILL_IMAGE";
    public static final int MAX_PENDING_PER_SPACE=3,MAX_BACKLOG=20,MAX_IMAGES=10,MAX_SAVED_PER_SPACE=100;
    public static final long MAX_SPACE_BYTES=1024L*1024*1024,MAX_INSTANCE_BYTES=10L*1024*1024*1024;
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    public DocumentTaskRepository(JdbcTemplate jdbc,TenantTransactions transactions){this.jdbc=jdbc;this.transactions=transactions;}

    public record Receipt(UUID id,String kind,String status,String sha256,String filename,UUID candidateId,UUID sourceDocumentId,String diagnostic,int progressDone,int progressTotal,int attempts) {}
    private static final org.springframework.jdbc.core.RowMapper<Receipt> RECEIPT=(rows,index)->new Receipt(
        rows.getObject("id",UUID.class),rows.getString("kind"),rows.getString("status"),rows.getString("sha256"),
        rows.getString("filename"),rows.getObject("candidate_id",UUID.class),rows.getObject("source_document_id",UUID.class),
        rows.getString("diagnostic"),rows.getInt("progress_done"),rows.getInt("progress_total"),rows.getInt("attempts"));

    public Receipt receive(TenantContext tenant,String kind,String sha256,String filename,String mediaType,long size,InputStream content) throws IOException {
        return receive(tenant,kind,sha256,filename,mediaType,size,content,Map.of());
    }
    public Receipt receive(TenantContext tenant,String kind,String sha256,String filename,String mediaType,long size,InputStream content,
            Map<String,Object> context) throws IOException {
        return transactions.write(tenant,()->{
            var existing=jdbc.query("select * from document_task where space=? and kind=? and sha256=? and status in ('QUEUED','RUNNING','READY')",
                RECEIPT,tenant.tenant(),kind,sha256);
            if(!existing.isEmpty())return existing.getFirst();
            int pending=jdbc.queryForObject("select count(*) from document_task where space=? and status in ('QUEUED','RUNNING')",Integer.class,tenant.tenant());
            if(pending>=MAX_PENDING_PER_SPACE)throw new IllegalStateException("当前空间已有"+MAX_PENDING_PER_SPACE+"个文档在排队或处理，请等待完成后再上传");
            quota(tenant,size);
            int backlog=jdbc.queryForObject("select audit_document_backlog()",Integer.class);
            if(backlog>=MAX_BACKLOG)throw new IllegalStateException("平台文档处理队列已满，请稍后重试");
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
            return new Receipt(id,kind,"QUEUED",sha256,filename,null,source,"",0,0,0);
        });
    }
    /** One ordered image group: every part is its own immutable original, the task keeps the group identity. */
    public record Part(String filename,String mediaType,long size,String sha256,Path content) {}
    public Receipt receiveImages(TenantContext tenant,String kind,String groupSha256,List<Part> parts,Map<String,Object> context) throws IOException {
        if(parts.isEmpty()||parts.size()>MAX_IMAGES)throw new IllegalArgumentException("一次上传1至10张图片");
        return transactions.write(tenant,()->{
            var existing=jdbc.query("select * from document_task where space=? and kind=? and sha256=? and status in ('QUEUED','RUNNING','READY')",
                RECEIPT,tenant.tenant(),kind,groupSha256);
            if(!existing.isEmpty())return existing.getFirst();
            int pending=jdbc.queryForObject("select count(*) from document_task where space=? and status in ('QUEUED','RUNNING')",Integer.class,tenant.tenant());
            if(pending>=MAX_PENDING_PER_SPACE)throw new IllegalStateException("当前空间已有"+MAX_PENDING_PER_SPACE+"个文档在排队或处理，请等待完成后再上传");
            quota(tenant,parts.stream().mapToLong(Part::size).sum());
            int backlog=jdbc.queryForObject("select audit_document_backlog()",Integer.class);
            if(backlog>=MAX_BACKLOG)throw new IllegalStateException("平台文档处理队列已满，请稍后重试");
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
                        catch(IOException e){throw new UncheckedIOException(e);}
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
            return new Receipt(id,kind,"QUEUED",groupSha256,parts.getFirst().filename(),null,sources.getFirst(),"",0,0,0);
        });
    }
    private static String documentKind(String kind){
        return kind.startsWith("BILL_")?"INVOICE":"CONTRACT";
    }
    /** Approved per-tenant and per-instance disk budgets plus the saved-but-unconfirmed cap. */
    private void quota(TenantContext tenant,long size){
        int saved=jdbc.queryForObject("select count(*) from document_task where space=? and status in ('QUEUED','RUNNING','READY')",
            Integer.class,tenant.tenant());
        if(saved>=MAX_SAVED_PER_SPACE)throw new IllegalStateException("本空间已保存"+MAX_SAVED_PER_SPACE+"个未确认文档，请先确认或取消");
        long used=sum("select coalesce(sum(byte_size),0) from source_document where space=?",tenant.tenant());
        if(used+size>MAX_SPACE_BYTES)throw new IllegalStateException("本空间原件已达 1 GiB 上限，请先清理未确认文档");
        long total=jdbc.queryForObject("select audit_source_document_bytes()",Long.class);
        if(total+size>MAX_INSTANCE_BYTES)throw new IllegalStateException("平台原件已达 10 GiB 上限，请稍后重试");
    }
    private long sum(String sql,Object... args){
        Number value=jdbc.queryForObject(sql,Number.class,args);
        return value==null?0:value.longValue();
    }
    public List<UUID> imageParts(TenantContext tenant,UUID task){
        return transactions.read(tenant,()->jdbc.query("select source_document_id from document_task_image where space=? and task_id=? order by ordinal",
            (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),task));
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> context(TenantContext tenant,UUID task){
        return transactions.read(tenant,()->{
            String json=jdbc.queryForObject("select context::text from document_task where space=? and id=?",String.class,tenant.tenant(),task);
            return (Map<String,Object>)com.example.freightaudit.Json.MAPPER.convertValue(
                com.example.freightaudit.Json.parse(json),Map.class);
        });
    }
    public void copySource(TenantContext tenant,UUID sourceDocument,OutputStream output){
        transactions.read(tenant,()->jdbc.query("select content from source_document where space=? and id=? and content is not null",rows->{
            if(!rows.next())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            try(var input=rows.getBinaryStream(1)){input.transferTo(output);}catch(IOException e){throw new UncheckedIOException(e);}
            return null;
        },tenant.tenant(),sourceDocument));
    }
    public Receipt task(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->jdbc.queryForObject("select * from document_task where space=? and id=?",RECEIPT,tenant.tenant(),id));
    }
    public List<Map<String,Object>> recent(TenantContext tenant,int limit){
        if(limit<1||limit>50)throw new IllegalArgumentException("任务分页范围无效");
        return transactions.read(tenant,()->jdbc.queryForList("""
            select id,kind,status,filename,byte_size,progress_done,progress_total,diagnostic,candidate_id,created_at,started_at,finished_at,attempts
            from document_task where space=? order by created_at desc,id limit ?
            """,tenant.tenant(),limit));
    }
    public boolean claim(TenantContext tenant,UUID id,String owner,int leaseSeconds){
        return transactions.write(tenant,()->jdbc.update("""
            update document_task set status='RUNNING',started_at=coalesce(started_at,now()),attempts=attempts+1,
             lease_owner=?,lease_expires_at=now()+(?*interval '1 second')
            where space=? and id=? and status='QUEUED'
            """,owner,leaseSeconds,tenant.tenant(),id)==1);
    }
    public void progress(TenantContext tenant,UUID id,int done,int total){
        transactions.write(tenant,()->jdbc.update("update document_task set progress_done=?,progress_total=? where space=? and id=? and status='RUNNING'",
            Math.max(0,done),Math.max(0,total),tenant.tenant(),id));
    }
    public void ready(TenantContext tenant,UUID id,UUID candidate,int pages,Map<String,String> metrics){
        transactions.write(tenant,()->jdbc.update("""
            update document_task set status='READY',candidate_id=?,progress_done=?,progress_total=?,metrics=?::jsonb,
             finished_at=now(),lease_owner=null,lease_expires_at=null,diagnostic=''
            where space=? and id=? and status='RUNNING'
            """,candidate,pages,pages,write(metrics),tenant.tenant(),id));
    }
    public void fail(TenantContext tenant,UUID id,String reason,Map<String,String> metrics){
        transactions.write(tenant,()->jdbc.update("""
            update document_task set status='FAILED',diagnostic=?,metrics=?::jsonb,finished_at=now(),
             lease_owner=null,lease_expires_at=null
            where space=? and id=? and status='RUNNING'
            """,reason,write(metrics),tenant.tenant(),id));
    }
    public void completeCancel(TenantContext tenant,UUID id){
        transactions.write(tenant,()->jdbc.update("""
            update document_task set status='CANCELLED',finished_at=now(),cancelled_at=coalesce(cancelled_at,now()),
             lease_owner=null,lease_expires_at=null
            where space=? and id=? and status='RUNNING'
            """,tenant.tenant(),id));
    }
    /** Candidate, pages/blocks, task status and audit commit atomically. */
    public <T> T finish(TenantContext tenant,Supplier<T> action){
        return transactions.write(tenant,action);
    }
    public UUID sourceForCandidate(TenantContext tenant,UUID candidate){
        return transactions.read(tenant,()->jdbc.query("select source_document_id from document_task where space=? and candidate_id=? order by created_at desc limit 1",
            (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),candidate).stream().findFirst().orElse(null));
    }
    public void cancel(TenantContext tenant,UUID id){
        transactions.write(tenant,()->{
            int changed=jdbc.update("update document_task set status='CANCELLED',finished_at=now(),cancelled_by=?,cancelled_at=now() where space=? and id=? and status='QUEUED'",
                tenant.actor(),tenant.tenant(),id);
            if(changed==0){
                changed=jdbc.update("update document_task set cancel_requested=true,cancelled_by=? where space=? and id=? and status='RUNNING'",tenant.actor(),tenant.tenant(),id);
                if(changed==0)throw new IllegalArgumentException("只能取消排队中或处理中的上传任务");
            }
            event(tenant,"DOCUMENT_TASK_CANCEL",id,Map.of());
            return null;
        });
    }
    public boolean cancellationRequested(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->jdbc.queryForObject("select cancel_requested from document_task where space=? and id=?",Boolean.class,tenant.tenant(),id));
    }
    public byte[] sourceBytes(TenantContext tenant,UUID sourceDocument,long limit){
        return transactions.read(tenant,()->jdbc.query("select content from source_document where space=? and id=? and content is not null",rows->{
            if(!rows.next())throw new org.springframework.dao.EmptyResultDataAccessException(1);
            try(var input=rows.getBinaryStream(1)){
                var output=new ByteArrayOutputStream();
                byte[] buffer=new byte[64*1024];long total=0;int read;
                while((read=input.read(buffer))>0){
                    total+=read;if(total>limit)throw new IllegalArgumentException("原件超过处理上限");
                    output.write(buffer,0,read);
                }
                return output.toByteArray();
            }catch(IOException e){throw new UncheckedIOException(e);}
        },tenant.tenant(),sourceDocument));
    }
    /** Runs outside tenant scope: only when the uploader lost membership before the task started. */
    public boolean cancelOutsideTenant(UUID task,String reason){
        return Boolean.TRUE.equals(jdbc.queryForObject("select audit_cancel_document_task(?,?)",Boolean.class,task,reason));
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
}
