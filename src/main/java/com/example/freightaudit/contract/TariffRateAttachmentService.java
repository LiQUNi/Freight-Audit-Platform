package com.example.freightaudit.contract;

import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.security.TenantAccess;
import java.nio.file.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * D08: a rate workbook is received synchronously, parsed in the bounded process
 * outside any transaction, then its rows are stored in batches and stay immutable.
 */
@Service
public class TariffRateAttachmentService {
    public static final long MAX_BYTES=20L*1024*1024;
    private static final String MEDIA_TYPE="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private final TariffRateAttachmentRepository attachments;
    private final DocumentParser parser;
    private final TenantAccess access;
    public TariffRateAttachmentService(TariffRateAttachmentRepository attachments,DocumentParser parser,TenantAccess access){
        this.attachments=attachments;this.parser=parser;this.access=access;
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Object> upload(UUID version,MultipartFile file) throws Exception {
        var tenant=access.current();
        attachments.requireEditable(tenant,version);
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
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> list(UUID version){
        return attachments.list(access.current(),version);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Map<String,Object> rows(UUID attachment,int sheet,int offset,int limit){
        return attachments.rows(access.current(),attachment,sheet,offset,limit);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public Map<String,Object> map(UUID attachment,String field,int sheet,int row,int column){
        return attachments.map(access.current(),attachment,field,sheet,row,column);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
    public void clear(UUID attachment,String field){
        attachments.clear(access.current(),attachment,field);
    }
    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public UUID sourceDocument(UUID attachment){
        return attachments.sourceDocument(access.current(),attachment);
    }
}
