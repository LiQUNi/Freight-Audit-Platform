package com.example.freightaudit.contract;

import com.example.freightaudit.Json;
import com.example.freightaudit.document.RemoteDocumentClient;
import com.example.freightaudit.document.RemoteReplies;
import com.example.freightaudit.ingestion.SourceDocuments;
import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.security.TenantAccess;
import com.example.freightaudit.security.TenantContext;
import java.nio.file.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * D08 / V3-02-D：费率附件由 document 解析与保存（原件、行、诊断），宿主只保留合同版本
 * 归属（audit 关联表）、人工映射确认与发布门槛。本地模式保留原单体路径供回退。
 */
@Service
public class TariffRateAttachmentService {
    public static final long MAX_BYTES=20L*1024*1024;
    private static final String MEDIA_TYPE="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final Set<String> EDITABLE=Set.of(ContractRepository.DRAFT,ContractRepository.RETURNED,ContractRepository.IN_REVIEW);
    private final TariffRateAttachmentRepository attachments;
    private final DocumentParser parser;
    private final TenantAccess access;
    private final SourceDocuments documents;
    private final RemoteDocumentClient remote;
    private final RemoteReplies replies;
    private final boolean remoteEnabled;
    private final com.example.freightaudit.auditremote.AuditServiceClient audit;
    private final com.example.freightaudit.auditremote.AuditReplies auditReplies;
    public TariffRateAttachmentService(TariffRateAttachmentRepository attachments,DocumentParser parser,TenantAccess access){
        this(attachments,parser,access,null,null,null,false,null,null,false);
    }
    /** 旧测试基座用：document 远程 + 宿主归属（回退演练形态）。 */
    public TariffRateAttachmentService(TariffRateAttachmentRepository attachments,DocumentParser parser,TenantAccess access,
            SourceDocuments documents,RemoteDocumentClient remote,RemoteReplies replies,
            boolean remoteEnabled){
        this(attachments,parser,access,documents,remote,replies,remoteEnabled,null,null,false);
    }
    @Autowired
    public TariffRateAttachmentService(TariffRateAttachmentRepository attachments,DocumentParser parser,TenantAccess access,
            SourceDocuments documents,RemoteDocumentClient remote,RemoteReplies replies,
            @Value("${audit.document.remote-enabled:false}") boolean remoteEnabled,
            com.example.freightaudit.auditremote.AuditServiceClient audit,
            com.example.freightaudit.auditremote.AuditReplies auditReplies,
            @Value("${audit.remote.enabled:false}") boolean auditRemoteEnabled){
        this.attachments=attachments;this.parser=parser;this.access=access;this.documents=documents;
        this.remote=remote;this.replies=replies;this.remoteEnabled=remoteEnabled;
        this.audit=auditRemoteEnabled?audit:null;this.auditReplies=auditReplies;
    }
    /** 归属与映射写 audit（C2 起）；关闭时保留宿主导入路径供回退。 */
    private boolean auditRemote(){return audit!=null&&audit.enabled();}

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Object> upload(UUID version,MultipartFile file) throws Exception {
        var tenant=access.current();
        if(auditRemote())requireEditableRemote(tenant,version);
        else attachments.requireEditable(tenant,version);
        if(file==null||file.isEmpty())throw new IllegalArgumentException("请选择 XLSX 费率附件");
        if(file.getSize()>MAX_BYTES)throw new IllegalArgumentException("费率附件限 20 MiB，请另存精简后上传");
        String filename=DocumentTaskService.safeName(file.getOriginalFilename());
        if(!filename.toLowerCase(Locale.ROOT).endsWith(".xlsx"))throw new IllegalArgumentException("仅支持 .xlsx 费率附件，请另存为 Excel 工作簿");
        byte[] head=DocumentTaskService.head(file);
        if(!(head.length>=4&&head[0]=='P'&&head[1]=='K'&&head[2]==3&&head[3]==4))
            throw new IllegalArgumentException("文件不是有效的 XLSX 压缩包，请重新导出");
        Path directory=Path.of("work/document-processing");Files.createDirectories(directory);
        Path temp=Files.createTempFile(directory,"rate-",".xlsx");
        try{
            try(var input=file.getInputStream();var output=Files.newOutputStream(temp)){input.transferTo(output);}
            String sha=DocumentTaskService.sha256(temp);
            if(remoteEnabled)return uploadRemote(tenant,version,filename,temp,sha);
            var existing=attachments.completed(tenant,version,sha);
            if(existing!=null)return existing;
            UUID source=attachments.insertSource(tenant,
                new TariffRateAttachmentRepository.Part(filename,MEDIA_TYPE,Files.size(temp),sha,temp));
            UUID attachment=attachments.begin(tenant,version,source,sha,filename,Files.size(temp));
            try(var parsed=parser.parseXlsx(sandbox->Files.copy(temp,sandbox.resolve("input.xlsx")),null)){
                if("READY".equals(parsed.status)){
                    int rows=attachments.storeRows(tenant,attachment,parsed);
                    attachments.finish(tenant,attachment,parsed.sheets,rows);
                }else attachments.fail(tenant,attachment,parsed.reason);
            }
            return attachments.summary(tenant,attachment);
        }finally{Files.deleteIfExists(temp);}
    }
    private Map<String,Object> uploadRemote(TenantContext tenant,UUID version,String filename,Path temp,String sha) throws Exception {
        UUID existing=auditRemote()?auditAttachmentForContent(tenant,version,sha):attachments.attachmentIdForContent(tenant,version,sha);
        if(existing!=null)return summaryRemote(tenant,version,existing);
        var summary=replies.object(remote.uploadRateAttachment(tenant,filename,Files.readAllBytes(temp)));
        UUID attachment=UUID.fromString(String.valueOf(summary.get("id")));
        if(auditRemote())auditReplies.object(audit.attach(tenant,version,
            Json.write(Map.of("attachmentId",attachment.toString(),"sha256",Objects.toString(summary.get("sha256"),sha)))));
        else attachments.attach(tenant,version,attachment,Objects.toString(summary.get("sha256"),sha));
        return composeRemote(tenant,version,summary);
    }
    private void requireEditableRemote(TenantContext tenant,UUID version){
        var body=auditReplies.object(audit.contractStatus(tenant,version));
        if(!EDITABLE.contains(Objects.toString(body.get("status"),"")))
            throw new IllegalArgumentException("合同已发布或撤回，费率映射不可改写");
    }
    private UUID auditAttachmentForContent(TenantContext tenant,UUID version,String sha){        var found=auditReplies.object(audit.attachmentForContent(tenant,version,sha));
        Object id=found.get("attachment_id");
        return id==null?null:UUID.fromString(String.valueOf(id));
    }
    private Map<String,Object> summaryRemote(TenantContext tenant,UUID version,UUID attachment){
        return composeRemote(tenant,version,replies.object(remote.rateAttachment(tenant,attachment)));
    }
    private Map<String,Object> composeRemote(TenantContext tenant,UUID version,Map<String,Object> summary){
        if(auditRemote()){
            var out=new LinkedHashMap<String,Object>(summary);
            UUID id=UUID.fromString(String.valueOf(summary.get("id")));
            out.put("sourceUrl","/api/tariffs/attachments/"+id+"/source");
            out.put("mappings",auditReplies.list(audit.mappings(tenant,id)));
            String diagnostic=Objects.toString(summary.get("diagnostic"),"");
            out.put("warning",TariffRateAttachmentRepository.reason(diagnostic));
            out.put("usable",diagnostic.isEmpty());
            out.put("version_id",version);
            return out;
        }
        var out=attachments.compose(tenant,summary);
        out.put("version_id",version);
        return out;
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> list(UUID version){
        var tenant=access.current();
        if(!remoteEnabled)return attachments.list(tenant,version);
        var links=auditRemote()?auditReplies.list(audit.attachments(tenant,version)):attachments.attachments(tenant,version);
        if(links.isEmpty())return List.of();
        var ids=links.stream().map(link->link.get("attachment_id") instanceof UUID id?id:UUID.fromString(String.valueOf(link.get("attachment_id")))).toList();
        var byId=new LinkedHashMap<UUID,Map<String,Object>>();
        for(var summary:replies.list(remote.rateAttachmentSummaries(tenant,ids)))
            byId.put(UUID.fromString(String.valueOf(summary.get("id"))),summary);
        var result=new ArrayList<Map<String,Object>>();
        for(UUID id:ids){
            var summary=byId.get(id);
            if(summary!=null)result.add(composeRemote(tenant,version,summary));
        }
        return result;
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Map<String,Object> rows(UUID attachment,int sheet,int offset,int limit){
        var tenant=access.current();
        if(!remoteEnabled)return attachments.rows(tenant,attachment,sheet,offset,limit);
        return replies.object(remote.rateAttachmentRows(tenant,attachment,sheet,offset,limit));
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Object> map(UUID attachment,String field,int sheet,int row,int column){
        var tenant=access.current();
        if(!remoteEnabled)return attachments.map(tenant,attachment,field,sheet,row,column);
        if(!TariffRateAttachmentRepository.FIELDS.contains(field))throw new IllegalArgumentException("不支持的费率字段");
        if(sheet<1||sheet>10||row<1||row>1_000_000||column<1||column>32)throw new IllegalArgumentException("所选单元格位置无效");
        var version=auditRemote()?auditReplies.object(audit.attachmentVersion(tenant,attachment)):attachments.versionOf(tenant,attachment);
        if(!EDITABLE.contains(Objects.toString(version.get("status"),"")))throw new IllegalArgumentException("合同已发布或撤回，费率映射不可改写");
        var page=replies.object(remote.rateAttachmentRows(tenant,attachment,sheet,row-1,1));
        if(!Objects.toString(page.get("diagnostic"),"").isEmpty())
            throw new IllegalArgumentException("该附件未解析成功，不能确认费率，请重新上传");
        String text=null;
        for(var item:(List<?>)page.get("rows")){
            var cells=(Map<?,?>)item;
            if(((Number)cells.get("row_no")).intValue()!=row)continue;
            for(var cell:Json.parse(String.valueOf(cells.get("cells"))))
                if(cell.get(0).asInt()==column){text=cell.get(1).asText();break;}
            break;
        }
        if(text==null)throw new IllegalArgumentException("所选单元格为空，请重新选择");
        int value;
        try{value=TariffRateAttachmentRepository.interpret(field,text);}
        catch(IllegalArgumentException failure){
            throw new IllegalArgumentException(failure.getMessage()+"（第 "+sheet+" 表 第 "+row+" 行第 "+column+" 列）");
        }
        var saved=auditRemote()
            ?auditReplies.object(audit.map(tenant,attachment,Json.write(Map.of("field",field,"sheet",sheet,"row",row,"col",column,"raw",text,"value",value))))
            :attachments.recordMapping(tenant,attachment,(UUID)version.get("version_id"),field,sheet,row,column,text,value);
        var terms=ContractTerms.parse(Json.parse(String.valueOf(version.get("terms"))));
        Integer expected=TariffRateAttachmentRepository.expected(terms,field);
        var out=new LinkedHashMap<String,Object>(saved);
        out.put("expected",expected);out.put("conflict",expected!=null&&expected!=value);
        return out;
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public void clear(UUID attachment,String field){
        var tenant=access.current();
        if(auditRemote()){auditReplies.object(audit.clearMapping(tenant,attachment,field));return;}
        attachments.clear(tenant,attachment,field);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public UUID sourceDocument(UUID attachment){
        var tenant=access.current();
        if(!remoteEnabled)return attachments.sourceDocument(tenant,attachment);
        return UUID.fromString(String.valueOf(replies.object(remote.rateAttachment(tenant,attachment)).get("source_document_id")));
    }

    /** 原件下载：本地读宿主 source_document，远程由 document 提供同一授权流。 */
    public ResponseEntity<StreamingResponseBody> source(UUID attachment){
        var tenant=access.current();
        if(remoteEnabled){
            var summary=replies.object(remote.rateAttachment(tenant,attachment));
            String name=filename(Objects.toString(summary.get("filename"),""));
            long size=((Number)summary.get("byte_size")).longValue();
            var reply=remote.rateAttachmentSource(tenant,attachment);
            replies.requireOk(reply);
            byte[] bytes=reply.body();
            return download(name,size,output->output.write(bytes));
        }
        var document=documents.get(tenant,attachments.sourceDocument(tenant,attachment));
        return download(filename(document.filename()),document.byteSize(),
            output->documents.copyTo(tenant,document.id(),output));
    }
    private ResponseEntity<StreamingResponseBody> download(String name,long size,StreamingResponseBody body){
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(size)
            .header(HttpHeaders.CONTENT_DISPOSITION,org.springframework.http.ContentDisposition.attachment()
                .filename(name,java.nio.charset.StandardCharsets.UTF_8).build().toString())
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore())
            .body(body);
    }
    public static String filename(String raw){
        String name=Objects.toString(raw,"").replaceAll("[\\r\\n\\x00/\\\\]","_");
        return name.isBlank()||name.length()>180?"rate-attachment.xlsx":name;
    }
}
