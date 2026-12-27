package com.example.freightaudit.audit.ingestion;

import com.example.freightaudit.audit.document.RemoteDocumentClient;
import com.example.freightaudit.audit.reconciliation.BillCandidateRepository;
import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.security.TenantAccess;
import com.example.freightaudit.audit.security.TenantContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * D12: provider statements delivered as CSV/XLSX are mapped deterministically into
 * bill review lines. A reviewer still sees the original and confirms the lines;
 * confirmation then reuses the same charge-fact and recalculation path as an OCR
 * receipt, so a spreadsheet cannot bypass human review.
 *
 * V3-04-D：原件由 document 保存（受控引用 id），复核事实写 audit 的 bill_review(_line)。
 */
@Service
public class BillStatementImportService {
    private static final long MAX_BYTES=20L*1024*1024;
    private final ParcelRelationRepository relations;
    private final BillCandidateRepository bills;
    private final TenantAccess access;
    private final RemoteDocumentClient documents;
    public BillStatementImportService(ParcelRelationRepository relations,BillCandidateRepository bills,
            TenantAccess access,RemoteDocumentClient documents){
        this.relations=relations;this.bills=bills;this.access=access;this.documents=documents;
    }

    public Map<String,Object> upload(String carrier,String contract,MultipartFile file){
        if(carrier==null||!carrier.matches("[a-zA-Z0-9_-]{1,80}"))throw new IllegalArgumentException("请选择或填写有效的承运商编号");
        if(contract==null||contract.isBlank()||contract.length()>80)throw new IllegalArgumentException("请填写合同业务号");
        if(file==null||file.isEmpty())throw new IllegalArgumentException("请选择账单表（CSV 或 XLSX）");
        if(file.getSize()>MAX_BYTES)throw new IllegalArgumentException("账单表限 20 MiB 以内");
        var tenant=access.current();
        var parsed=BillStatementParser.parse(file);
        int lines=parsed.lineCount();
        if(lines>BillStatementParser.MAX_LINES)
            throw new IllegalArgumentException("单个账单候选最多 "+BillStatementParser.MAX_LINES+" 行，请拆分账单或使用关系导入");
        // 原件登记在业务事务外完成，避免把外部调用放进数据库长事务。
        UUID document=storeOriginal(tenant,file);
        var mapped=mapped(parsed);
        return relations.inWrite(tenant,()->{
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
            UUID bill=bills.statementCandidate(tenant,document,carrier,contract,parsed.statement(),"SHEET",mapped);
            var out=new LinkedHashMap<String,Object>();
            out.put("billId",bill);out.put("statement",parsed.statement());out.put("status","READY");
            out.put("lines",lines);out.put("duplicate",false);
            return out;
        });
    }

    private UUID storeOriginal(TenantContext tenant,MultipartFile file){
        String raw=java.util.Objects.toString(file.getOriginalFilename(),"").replaceAll(".*[/\\\\]","").strip();
        boolean xlsx=raw.toLowerCase(Locale.ROOT).endsWith(".xlsx");
        String name=raw.isEmpty()||raw.length()>120?(xlsx?"bill.xlsx":"bill.csv"):raw;
        String media=xlsx
            ?"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet":"text/csv";
        try{
            var reply=documents.storeOriginal(tenant,"INVOICE",name,media,file.getBytes());
            if(reply.status()<200||reply.status()>=300)
                throw new IllegalStateException("账单表原件登记失败（document "+reply.status()+"）");
            String id=com.example.freightaudit.audit.Json.s(
                com.example.freightaudit.audit.Json.parse(new String(reply.body(),StandardCharsets.UTF_8)),"id");
            return UUID.fromString(id);
        }catch(IOException e){throw new IllegalArgumentException("无法读取账单表，请检查文件格式");}
    }

    /** Wide statement rows expand into the same charge/credit facts a human would type. */
    public static List<BillCandidateRepository.Line> mapped(BillStatementParser.Parsed parsed){
        var lines=new java.util.ArrayList<BillCandidateRepository.Line>();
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
}
