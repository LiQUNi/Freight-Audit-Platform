package com.example.freightaudit.document.domain;

import com.example.freightaudit.document.Json;
import com.example.freightaudit.document.domain.mapper.BinaryStream;
import com.example.freightaudit.document.domain.mapper.RateAttachmentMapper;
import com.example.freightaudit.document.parser.DocumentParser;
import com.example.freightaudit.document.security.DocumentApiException;
import com.example.freightaudit.document.security.EnvelopeVerifier;
import com.example.freightaudit.document.security.TenantContext;
import com.example.freightaudit.document.security.TenantScope;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * V3-02-D / 02-09：费率附件原件、解析行与诊断归 document（02 前这些写入在宿主）。
 * 一次上传在事务外完成受限进程解析；原件/附件头先落库，行按批写入，完成后冻结诊断。
 * 合同版本归属与人工映射确认仍归 audit（宿主），不在本库保存 version_id。
 */
@Service
public class RateAttachmentService {
    public static final long MAX_BYTES=20L*1024*1024;
    private static final String MEDIA_TYPE="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private final RateAttachmentMapper queries;
    private final TenantScope scope;
    private final DocumentParser parser;
    public RateAttachmentService(RateAttachmentMapper queries,TenantScope scope,DocumentParser parser){
        this.queries=queries;this.scope=scope;this.parser=parser;
    }

    public Map<String,Object> upload(TenantContext tenant,byte[] bytes,String originalFilename) throws Exception {
        if(bytes==null||bytes.length==0)throw DocumentApiException.validation("上传文件为空");
        if(bytes.length>MAX_BYTES)throw DocumentApiException.validation("费率附件限 20 MiB，请另存精简后上传");
        String filename=DocumentIntakeService.safeName(originalFilename);
        if(!filename.toLowerCase(Locale.ROOT).endsWith(".xlsx"))
            throw DocumentApiException.validation("仅支持 .xlsx 费率附件，请另存为 Excel 工作簿");
        if(!(bytes.length>=4&&bytes[0]=='P'&&bytes[1]=='K'&&bytes[2]==3&&bytes[3]==4))
            throw DocumentApiException.validation("文件不是有效的 XLSX 压缩包，请重新导出");
        String sha=EnvelopeVerifier.sha256(bytes);
        UUID attachment=UUID.randomUUID();
        scope.write(tenant,()->{
            UUID source=queries.sourceIds(tenant.tenant(),sha).stream().findFirst().orElse(null);
            UUID sourceId=source==null?UUID.randomUUID():source;
            if(source==null){
                queries.insertSourceDocumentBytes(sourceId,tenant.tenant(),sha,MEDIA_TYPE,filename,bytes.length,
                    tenant.actor(),bytes);
            }
            queries.insertAttachment(attachment,tenant.tenant(),sourceId,sha,filename,bytes.length,tenant.actor());
            return null;
        });
        try(var parsed=parser.parseXlsx(bytes,null)){
            if("READY".equals(parsed.status)){
                int rows=storeRows(tenant,attachment,parsed);
                finish(tenant,attachment,parsed.sheets,rows);
            }else{
                fail(tenant,attachment,parsed.reason);
            }
        }
        return summary(tenant,attachment);
    }

    private int storeRows(TenantContext tenant,UUID attachment,DocumentParser.ParsedXlsx parsed) throws Exception {
        var batch=new ArrayList<Map<String,Object>>();
        int[] count={0};
        parsed.forEachRow((sheet,row,cells)->{
            batch.add(Map.of("space",tenant.tenant(),"attachment_id",attachment,"sheet_index",sheet,
                "row_no",row,"cells",cells.stream()
                    .map(cell->new Object[]{cell.column(),cell.text(),cell.type()}).toList()));
            count[0]++;
            if(batch.size()>=500)flush(tenant,batch);
        });
        flush(tenant,batch);
        return count[0];
    }
    private void flush(TenantContext tenant,List<Map<String,Object>> batch){
        if(batch.isEmpty())return;
        String rows=Json.write(List.copyOf(batch));batch.clear();
        scope.write(tenant,()->{
            queries.insertRows(rows);
            return null;
        });
    }
    private void finish(TenantContext tenant,UUID attachment,List<DocumentParser.ParsedSheet> sheets,int rows){
        scope.write(tenant,()->{
            var encoded=new ArrayList<Map<String,Object>>();
            for(var sheet:sheets)encoded.add(Map.of("index",sheet.index(),"name",sheet.name(),"rows",sheet.rows()));
            int changed=queries.finishAttachment(tenant.tenant(),attachment,Json.write(encoded),rows);
            if(changed!=1)throw new IllegalStateException("费率附件状态已变化，请重新上传");
            event(tenant,"TARIFF_RATE_ATTACHMENT",attachment,Map.of("rows",rows,"sheets",sheets.size()));
            return null;
        });
    }
    private void fail(TenantContext tenant,UUID attachment,String reason){
        String diagnostic=reason==null||reason.isBlank()?"WORKER_FAILED":reason;
        scope.write(tenant,()->{
            queries.failAttachment(tenant.tenant(),attachment,
                diagnostic.length()>200?diagnostic.substring(0,200):diagnostic);
            return null;
        });
    }

    public Map<String,Object> summary(TenantContext tenant,UUID attachment){
        return scope.read(tenant,()->{
            var row=queries.summaryRow(tenant.tenant(),attachment);
            if(row==null)throw DocumentApiException.notFound("费率附件不存在或无权访问");
            return detailed(row);
        });
    }
    public List<Map<String,Object>> summaries(TenantContext tenant,List<UUID> ids){
        if(ids==null||ids.isEmpty()||ids.size()>20)throw DocumentApiException.validation("附件摘要范围无效");
        return scope.read(tenant,()->{
            var result=new ArrayList<Map<String,Object>>();
            for(UUID id:ids){
                var row=queries.summaryRow(tenant.tenant(),id);
                if(row!=null)result.add(detailed(row));
            }
            return result;
        });
    }
    public Map<String,Object> rows(TenantContext tenant,UUID attachment,int sheet,int offset,int limit){
        if(sheet<1||sheet>10)throw DocumentApiException.validation("工作表序号无效");
        if(offset<0||limit<1||limit>200)throw DocumentApiException.validation("行分页范围无效");
        return scope.read(tenant,()->{
            var header=queries.header(tenant.tenant(),attachment);
            if(header==null)throw DocumentApiException.notFound("费率附件不存在或无权访问");
            int total=queries.countRows(tenant.tenant(),attachment,sheet);
            var rows=queries.rowsPage(tenant.tenant(),attachment,sheet,limit,offset);
            var out=new LinkedHashMap<String,Object>();
            out.put("sheets",Json.MAPPER.convertValue(Json.parse(String.valueOf(header.get("sheets"))),List.class));
            out.put("diagnostic",header.get("diagnostic"));
            out.put("sheet",sheet);out.put("offset",offset);out.put("total",total);
            out.put("rows",rows);
            return out;
        });
    }
    /** 行内容只经此读取供宿主确认映射；行不可变，因此同位置内容稳定。 */
    public Map<String,Object> source(TenantContext tenant,UUID attachment){
        return scope.read(tenant,()->{
            var row=queries.source(tenant.tenant(),attachment);
            if(row==null)throw DocumentApiException.notFound("费率附件原件不存在或无权访问");
            return row;
        });
    }
    public void copySource(TenantContext tenant,UUID attachment,OutputStream output){
        scope.read(tenant,()->{
            boolean[] found={false};
            java.io.IOException[] failure={null};
            queries.streamSourceContent(tenant.tenant(),attachment,context->{
                found[0]=true;
                try(InputStream input=context.getResultObject().getValue()){input.transferTo(output);}
                catch(java.io.IOException error){failure[0]=error;}
            });
            if(failure[0]!=null)throw new UncheckedIOException(failure[0]);
            if(!found[0])throw DocumentApiException.notFound("费率附件原件不存在或无权访问");
            return null;
        });
    }
    private Map<String,Object> detailed(Map<String,Object> row){
        var out=new LinkedHashMap<String,Object>(row);
        out.put("sheets",Json.MAPPER.convertValue(Json.parse(String.valueOf(row.get("sheets"))),List.class));
        return out;
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        queries.insertEvent(tenant.actor(),action,id.toString(),Json.write(detail),tenant.tenant());
    }
}
