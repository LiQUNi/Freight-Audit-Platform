package com.example.freightaudit.document.domain;

import static com.example.freightaudit.document.Json.write;
import com.example.freightaudit.document.parser.DocumentParser;
import com.example.freightaudit.document.security.TenantContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 不可变提取事实的本地写入：候选行、页图/块图与证据。
 * 只由 {@link DocumentRepository#finish} 在 document 本地事务内调用；
 * 跨服务候选投影归 audit（交接见 extraction-review-import 契约）。
 */
@Component
public class CandidateWriter {
    private final JdbcTemplate jdbc;
    public CandidateWriter(JdbcTemplate jdbc){this.jdbc=jdbc;}

    public UUID contractFromPdf(TenantContext tenant,String sha256,String filename,DocumentParser.Parsed parsed){
        return pages(tenant,sha256,"",filename,"PDF",parsed.pages);
    }
    public UUID contractFromImage(TenantContext tenant,String sha256,String filename,DocumentParser.Parsed parsed){
        return pages(tenant,sha256,"",filename,"IMAGE",parsed.pages);
    }
    private UUID pages(TenantContext tenant,String hash,String source,String filename,String kind,List<DocumentParser.ParsedPage> pages){
        UUID id=candidateRow(tenant,hash,source,filename,kind,"CONTRACT");
        for(var page:pages){
            try(var image=Files.newInputStream(page.image())){
                long size=Files.size(page.image());
                jdbc.update(connection->{
                    var statement=connection.prepareStatement("insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image) values(?,?,?,?,?,?,?,?::jsonb,?)");
                    statement.setString(1,tenant.tenant());statement.setObject(2,id);statement.setInt(3,page.number());
                    statement.setInt(4,page.width());statement.setInt(5,page.height());statement.setString(6,page.method());
                    statement.setString(7,page.text());statement.setString(8,page.anchors());statement.setBinaryStream(9,image,size);return statement;
                });
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        }
        event(tenant,"TARIFF_EXTRACT",id,Map.of("fields",0,"parseStatus","READY","pages",pages.size(),"sourceKind",kind));
        return id;
    }
    /**
     * 同步文本/合同 PDF 提取候选：字段与引用来自模型（或人工标记 manual），原件另存为
     * 不可变 source_document 并与候选同事务关联；只由本地事务包装器调用。
     */
    public record SyncCandidate(UUID candidate,UUID sourceDocument) {}
    public SyncCandidate contractSync(TenantContext tenant,String sha256,String maskedSource,Object fields,String model,String promptVersion,
            String filename,String mediaType,byte[] bytes,DocumentParser.Parsed parsed){
        UUID id=candidateRowSync(tenant,sha256,maskedSource,fields,model,promptVersion,filename,bytes,parsed);
        UUID source=jdbc.query("select id from source_document where space=? and kind='CONTRACT' and sha256=? and candidate_id is not null",
            (rows,index)->rows.getObject(1,UUID.class),tenant.tenant(),sha256).stream().findFirst().orElse(null);
        if(source==null){
            source=UUID.randomUUID();UUID document=source;
            jdbc.update("""
                insert into source_document(id,space,kind,sha256,media_type,filename,byte_size,uploaded_by,candidate_id)
                values(?,?,'CONTRACT',?,?,?,?,?,?)
                """,document,tenant.tenant(),sha256,mediaType,filename,bytes.length,tenant.actor(),id);
        }
        if(parsed!=null)for(var page:parsed.pages){
            try(var image=Files.newInputStream(page.image())){
                long size=Files.size(page.image());
                jdbc.update(connection->{
                    var statement=connection.prepareStatement("insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image) values(?,?,?,?,?,?,?,?::jsonb,?)");
                    statement.setString(1,tenant.tenant());statement.setObject(2,id);statement.setInt(3,page.number());
                    statement.setInt(4,page.width());statement.setInt(5,page.height());statement.setString(6,page.method());
                    statement.setString(7,page.text());statement.setString(8,page.anchors());statement.setBinaryStream(9,image,size);return statement;
                });
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        }
        event(tenant,"TARIFF_EXTRACT",id,Map.of("fields",fields instanceof Map<?,?> map?map.size():0,
            "parseStatus",parsed==null?"LEGACY":parsed.status,"pages",parsed==null?0:parsed.pages.size(),"model",model));
        return new SyncCandidate(id,source);
    }
    public UUID contractFromDocx(TenantContext tenant,String sha256,String filename,DocumentParser.ParsedDocx parsed){
        UUID id=candidateRow(tenant,sha256,"",filename,"DOCX","CONTRACT");
        for(var block:parsed.blocks){
            if(block.image()==null){
                jdbc.update("insert into tariff_candidate_block(space,candidate_id,block_number,kind,label,text_content,anchors) values(?,?,?,?,?,?,?::jsonb)",
                    tenant.tenant(),id,block.number(),block.kind(),block.label(),block.text(),block.anchors());
            }else try(var image=Files.newInputStream(block.image())){
                long size=Files.size(block.image());
                jdbc.update(connection->{
                    var statement=connection.prepareStatement("insert into tariff_candidate_block(space,candidate_id,block_number,kind,label,text_content,anchors,image,width,height) values(?,?,?,?,?,?,?::jsonb,?,?,?)");
                    statement.setString(1,tenant.tenant());statement.setObject(2,id);statement.setInt(3,block.number());
                    statement.setString(4,block.kind());statement.setString(5,block.label());statement.setString(6,block.text());
                    statement.setString(7,block.anchors());statement.setBinaryStream(8,image,size);
                    statement.setInt(9,block.width());statement.setInt(10,block.height());return statement;
                });
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        }
        event(tenant,"TARIFF_EXTRACT",id,Map.of("fields",0,"parseStatus",parsed.status,"blocks",parsed.blocks.size(),"sourceKind","DOCX"));
        return id;
    }
    /**
     * 账单候选：document 只保存原件解析与信封关联；承运商/合同/对账单号保留在
     * document_task.context 快照，人工录入与确认归 audit。
     */
    public UUID billFromPdf(TenantContext tenant,UUID taskId,UUID sourceDocumentId,String sha256,String filename,
            String carrier,String contract,String statement,List<DocumentParser.ParsedPage> pages){
        return bill(tenant,taskId,sourceDocumentId,sha256,filename,"PDF",carrier,contract,statement,pages);
    }
    public UUID billFromImage(TenantContext tenant,UUID taskId,UUID sourceDocumentId,String sha256,String filename,
            String carrier,String contract,String statement,List<DocumentParser.ParsedPage> pages){
        return bill(tenant,taskId,sourceDocumentId,sha256,filename,"IMAGE",carrier,contract,statement,pages);
    }
    private UUID bill(TenantContext tenant,UUID taskId,UUID sourceDocumentId,String sha256,String filename,
            String sourceKind,String carrier,String contract,String statement,List<DocumentParser.ParsedPage> pages){
        UUID candidate=candidateRow(tenant,sha256,sourceKind.equals("PDF")?"账单原件":"账单图片原件",filename,sourceKind,"BILL");
        for(var page:pages){
            try(var image=Files.newInputStream(page.image())){
                long size=Files.size(page.image());
                jdbc.update(connection->{
                    var insert=connection.prepareStatement("""
                        insert into tariff_candidate_page(space,candidate_id,page_number,width,height,method,text_content,anchors,image)
                        values(?,?,?,?,?,?,?,?::jsonb,?)
                        """);
                    insert.setString(1,tenant.tenant());insert.setObject(2,candidate);insert.setInt(3,page.number());
                    insert.setInt(4,page.width());insert.setInt(5,page.height());insert.setString(6,page.method());
                    insert.setString(7,page.text());insert.setString(8,page.anchors());insert.setBinaryStream(9,image,size);
                    return insert;
                });
            }catch(IOException failure){throw new UncheckedIOException(failure);}
        }
        UUID bill=UUID.randomUUID();
        jdbc.update("""
            insert into bill_candidate(id,space,task_id,candidate_id,source_document_id,source_kind,filled_by)
            values(?,?,?,?,?,?,?)
            """,bill,tenant.tenant(),taskId,candidate,sourceDocumentId,sourceKind,tenant.actor());
        event(tenant,"BILL_CANDIDATE_READY",bill,Map.of("task",taskId.toString(),"candidate",candidate.toString(),
            "pages",pages.size(),"sourceKind",sourceKind,"carrier",carrier,"contract",contract,"statement",statement));
        return candidate;
    }
    private UUID candidateRowSync(TenantContext tenant,String hash,String maskedSource,Object fields,String model,String promptVersion,
            String filename,byte[] bytes,DocumentParser.Parsed parsed){
        UUID id=UUID.randomUUID();
        jdbc.update("""
            insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename,
             source_bytes,parse_status,parse_diagnostic,parse_metrics,source_kind,purpose)
            values(?,?,?,?,?,?::jsonb,?,?,?,?,?,?,?::jsonb,'PDF','CONTRACT')
            """,id,tenant.tenant(),tenant.actor(),hash,maskedSource,write(fields),model,promptVersion,filename,bytes,
            parsed==null?"LEGACY":parsed.status,parsed==null?"":parsed.reason,
            write(parsed==null?Map.of():parsed.metrics));
        return id;
    }
    private UUID candidateRow(TenantContext tenant,String hash,String source,String filename,String kind,String purpose){
        UUID id=UUID.randomUUID();
        jdbc.update("""
            insert into tariff_candidate(id,space,actor,source_hash,masked_source,prediction,model,prompt_version,source_filename,
             source_bytes,parse_status,parse_diagnostic,parse_metrics,source_kind,purpose)
            values(?,?,?,?,?,'{}'::jsonb,'manual','source-1',?,null,'READY','','{}'::jsonb,?,?)
            """,id,tenant.tenant(),tenant.actor(),hash,source,filename,kind,purpose);
        return id;
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
}
