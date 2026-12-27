package com.example.freightaudit.ingestion;

import com.example.freightaudit.ingestion.document.DocumentParser;
import com.example.freightaudit.reconciliation.*;
import com.example.freightaudit.security.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * D12: provider statements delivered as CSV/XLSX are mapped deterministically into
 * bill candidate lines. A reviewer still sees the original and confirms the lines;
 * confirmation then reuses the same charge-fact and recalculation path as an OCR
 * receipt, so a spreadsheet cannot bypass human review.
 */
@Service
public class BillStatementImportService {
    private static final long MAX_BYTES=20L*1024*1024;
    private final ParcelRelationRepository relations;
    private final BillCandidateRepository bills;
    private final TenantAccess access;
    private final DocumentParser parser;
    private final com.example.freightaudit.auditremote.AuditServiceClient audit;
    private final com.example.freightaudit.auditremote.AuditReplies auditReplies;
    public BillStatementImportService(ParcelRelationRepository relations,BillCandidateRepository bills,
            TenantAccess access,DocumentParser parser){
        this(relations,bills,access,parser,null,null,false);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public BillStatementImportService(ParcelRelationRepository relations,BillCandidateRepository bills,
            TenantAccess access,DocumentParser parser,
            com.example.freightaudit.auditremote.AuditServiceClient audit,
            com.example.freightaudit.auditremote.AuditReplies auditReplies,
            @org.springframework.beans.factory.annotation.Value("${audit.remote.enabled:false}") boolean auditRemoteEnabled){
        this.relations=relations;this.bills=bills;this.access=access;this.parser=parser;
        this.audit=auditRemoteEnabled?audit:null;this.auditReplies=auditReplies;
    }
    private boolean auditRemote(){return audit!=null&&audit.enabled();}

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS')")
    public Map<String,Object> upload(String carrier,String contract,MultipartFile file){
        if(auditRemote()){
            if(file==null||file.isEmpty())throw new IllegalArgumentException("请选择账单表（CSV 或 XLSX）");
            String filename=com.example.freightaudit.contract.DocumentTaskService.safeName(file.getOriginalFilename());
            String lower=filename.toLowerCase(Locale.ROOT);
            String media=lower.endsWith(".xlsx")
                ?"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet":"text/csv";
            try{
                return auditReplies.object(audit.billStatement(access.current(),carrier,contract,
                    new com.example.freightaudit.auditremote.AuditServiceClient.Part("file",filename,media,file.getBytes())));
            }catch(IOException failure){throw new IllegalArgumentException("无法读取账单表，请检查文件格式");}
        }
        if(carrier==null||!carrier.matches("[a-zA-Z0-9_-]{1,80}"))throw new IllegalArgumentException("请选择或填写有效的承运商编号");
        if(contract==null||contract.isBlank()||contract.length()>80)throw new IllegalArgumentException("请填写合同业务号");
        if(file==null||file.isEmpty())throw new IllegalArgumentException("请选择账单表（CSV 或 XLSX）");
        if(file.getSize()>MAX_BYTES)throw new IllegalArgumentException("账单表限 20 MiB 以内");
        String name=com.example.freightaudit.contract.DocumentTaskService.safeName(file.getOriginalFilename());
        String lower=name.toLowerCase(Locale.ROOT);
        boolean xlsx=lower.endsWith(".xlsx"),csv=lower.endsWith(".csv");
        if(!xlsx&&!csv)throw new IllegalArgumentException("账单表仅支持 CSV 或 XLSX，请使用模板重新导出");
        var tenant=access.current();
        BillStatementParser.Parsed parsed;
        String sha;
        try{
            if(csv){
                sha=sha256(file);
                try(var input=file.getInputStream()){parsed=BillStatementParser.parseCsv(input,file.getSize());}
            }else{
                byte[] bytes=file.getBytes();
                sha=sha256(bytes);
                parsed=BillStatementParser.parseXlsx(parser,bytes);
            }
        }catch(IOException e){throw new IllegalArgumentException("无法读取账单表，请检查文件格式");}
        int lines=parsed.lineCount();
        if(lines>BillStatementParser.MAX_LINES)
            throw new IllegalArgumentException("单个账单候选最多 "+BillStatementParser.MAX_LINES+" 行，请拆分账单或使用关系导入");
        String snapshot=sha,name_=name,media=xlsx
            ?"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet":"text/csv";
        var prepared=relations.inWrite(tenant,()->{
            UUID document;
            try(var stream=file.getInputStream()){
                document=relations.sourceDocument(tenant,"INVOICE",sha,media,name_,file.getSize(),tenant.actor(),stream);
            }catch(IOException e){throw new UncheckedIOException(e);}
            var existing=bills.bySource(tenant,document);
            if(existing!=null){
                if(!carrier.equals(existing.get("carrier"))||!contract.equals(existing.get("contract_number")))
                    throw new IllegalArgumentException("该账单文件已用于其他承运商或合同（"+existing.get("carrier")+" / "
                        +existing.get("contract_number")+"），请勿跨合同重复使用");
                var out=new LinkedHashMap<String,Object>();
                out.put("billId",existing.get("id"));out.put("statement",existing.get("statement_number"));
                out.put("status",existing.get("status"));out.put("lines",lines);out.put("duplicate",true);
                return out;
            }
            var mapped=mapped(parsed);
            UUID bill=bills.statementCandidate(tenant,document,carrier,contract,parsed.statement(),"SHEET",mapped);
            var out=new LinkedHashMap<String,Object>();
            out.put("billId",bill);out.put("statement",parsed.statement());out.put("status","READY");
            out.put("lines",lines);out.put("duplicate",false);out.put("sha256",snapshot);
            return out;
        });
        return prepared;
    }

    /** Wide statement rows expand into the same charge/credit facts a human would type. */
    public static List<BillCandidateRepository.Line> mapped(BillStatementParser.Parsed parsed){
        var lines=new ArrayList<BillCandidateRepository.Line>();
        for(var row:parsed.rows()){
            int number=lines.size()+1;
            lines.add(new BillCandidateRepository.Line(number,row.baseLine(),row.trackingRaw(),row.trackingNormalized(),
                "BASE","ORIGINAL","",row.grams(),row.baseCents(),null,"[]",
                "账单表第 "+row.number()+" 行基础费列原值"));
            if(!row.suppLine().isEmpty())
                lines.add(new BillCandidateRepository.Line(++number,row.suppLine(),row.trackingRaw(),row.trackingNormalized(),
                    "ADJUSTMENT","SUPPLEMENT",row.suppRef(),row.grams(),row.suppCents(),null,"[]",
                    "账单表第 "+row.number()+" 行补收列原值"));
            if(!row.creditLine().isEmpty())
                lines.add(new BillCandidateRepository.Line(++number,row.creditLine(),row.trackingRaw(),row.trackingNormalized(),
                    "ADJUSTMENT","CREDIT",row.creditRef(),row.grams(),row.creditCents(),null,"[]",
                    "账单表第 "+row.number()+" 行冲销列原值"));
        }
        return lines;
    }

    private static String sha256(MultipartFile file){
        try(var input=file.getInputStream()){return sha256(input);}
        catch(IOException e){throw new IllegalArgumentException("无法读取上传文件");}
    }
    private static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static String sha256(InputStream input){
        try{
            var digest=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[64*1024];int read;
            while((read=input.read(buffer))>0)digest.update(buffer,0,read);
            return HexFormat.of().formatHex(digest.digest());
        }catch(IOException e){throw new IllegalArgumentException("无法读取上传文件");}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
