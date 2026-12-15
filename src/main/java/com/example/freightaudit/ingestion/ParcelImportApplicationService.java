package com.example.freightaudit.ingestion;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.ingestion.AuditStore;
import com.example.freightaudit.reconciliation.TrackingId;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import com.example.freightaudit.web.*;


@org.springframework.stereotype.Service

@PreAuthorize("hasAnyRole('OWNER','ADMIN','LOGISTICS')")
public class ParcelImportApplicationService {
    private final AuditStore store;
    public ParcelImportApplicationService(AuditStore store){this.store=store;}
    static final Map<String,String> templates=Map.of(
        "rates","费率编号,起始日期,截止日期,首重分,续重分,偏远费分\nR1,2026-10-01,2026-10-15,2880,1450,1200\nR2,2026-10-16,2026-10-31,3120,1600,1400",
        "warehouse","运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消\nCN001,2026-10-15,500,10,10,10,否,否\nCN002,2026-10-16,501,10,10,10,否,否",
        "bills","账单号,行号,运单号,费目,计费克,收费分\nOCT1,L1,CN001,BASE,500,2880\nOCT2,L2,CN002,BASE,1000,5200");
    
    public ResponseEntity<String> template( String kind){
        if(!templates.containsKey(kind))throw new IllegalArgumentException("未找到模板");
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename="+kind+".csv")
            .header("Content-Type","text/csv;charset=UTF-8").body("\ufeff"+templates.get(kind)+"\n");
    }
    private List<CSVRecord> records(String kind,MultipartFile file)throws IOException {
        String filename=Objects.toString(file.getOriginalFilename(),"").toLowerCase(Locale.ROOT);
        if(!filename.endsWith(".csv")&&!filename.endsWith(".xlsx"))throw new IllegalArgumentException("只支持 CSV 或 XLSX");
        String content=filename.endsWith(".xlsx")?WorkbookInput.csv(file):new String(file.getBytes(),StandardCharsets.UTF_8).replaceFirst("^\\uFEFF","");
        try(var parser=CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setTrim(false).get().parse(new StringReader(content))){
            if(!String.join(",",parser.getHeaderNames()).equals(templates.get(kind).split("\n")[0]))throw new IllegalArgumentException("表头不正确，请使用相应模板");
            var rows=parser.getRecords();
            for(var row:rows)if(!row.isConsistent())throw new IllegalArgumentException("第 "+(row.getRecordNumber()+1)+" 行列数不匹配");
            if(rows.isEmpty())throw new IllegalArgumentException("文件没有数据行");
            return rows;
        }
    }
    private int number(CSVRecord r,int i,int min){
        int n=Integer.parseInt(r.get(i).strip());
        if(n<min)throw new IllegalArgumentException("请检查第 "+(i+1)+" 列数值");
        return n;
    }
    private boolean flag(String v){
        v=v.strip();
        if(!Set.of("是","否").contains(v))throw new IllegalArgumentException("请填写是或否");
        return v.equals("是");
    }
    
    public Map<String,Object> upload( String name, String carrier, String contract,
         int divisor, MultipartFile rates, MultipartFile warehouse,
         MultipartFile bills, String confirmation,java.security.Principal actor)throws IOException{
        if(name.isBlank()||name.length()>160||!carrier.matches("[a-zA-Z0-9_-]{1,80}")||contract.isBlank()||divisor<1)
            throw new IllegalArgumentException("请检查名称、承运商编号、合同和体积除数");
        var data=MAPPER.createObjectNode().put("kind","PARCEL").put("name",name);
        var terms=data.putObject("contract").put("carrierId",carrier).put("contractId",contract).put("currency","CNY")
            .put("volumetricDivisorCm3PerKg",divisor).put("billingIncrementGrams",500).put("rateDateBasis","shipDate");
        var rs=terms.putArray("rates");var ss=data.putArray("shipments");var bs=data.putArray("statements");
        Map<String,ArrayNode> statements=new LinkedHashMap<>();
        Set<String> ids=new HashSet<>(),lineIds=new HashSet<>(),versions=new HashSet<>();
        int unknown=0;
        String where="费率表";
        try{
            if(rates==null||rates.isEmpty()){
                var published=store.jdbc().queryForList("""
                    select terms::text from tariff_version where space=? and carrier=? and contract=? and divisor=?
                    and published_at is not null order by start_date
                    """,String.class,store.space(),carrier,contract,divisor);
                if(published.isEmpty())throw new IllegalArgumentException("未找到匹配的已发布合同，请检查承运商、合同编号和体积除数");
                for(var version:published)rs.add(parse(version));
            }else for(var r:records("rates",rates)){
                where="费率表第 "+(r.getRecordNumber()+1)+" 行";
                var from=LocalDate.parse(r.get(1).strip());var to=LocalDate.parse(r.get(2).strip());
                if(from.isAfter(to)||!versions.add(r.get(0).strip())||r.get(0).isBlank())throw new IllegalArgumentException("日期倒置或编号无效");
                for(var previous:rs)if(from.toString().compareTo(s(previous,"through"))<=0&&to.toString().compareTo(s(previous,"from"))>=0)
                    throw new IllegalArgumentException("生效区间与 "+s(previous,"rateId")+" 重叠");
                rs.addObject().put("rateId",r.get(0).strip()).put("from",from.toString()).put("through",to.toString())
                  .put("first500gCents",number(r,3,0)).put("eachExtra500gCents",number(r,4,0)).put("remoteFeeCents",number(r,5,0));
            }
            where="运单表";
            for(var r:records("warehouse",warehouse)){
                where="运单表第 "+(r.getRecordNumber()+1)+" 行";
                String date=LocalDate.parse(r.get(1).strip()).toString();
                if(!ids.add(TrackingId.normalize(r.get(0))))throw new IllegalArgumentException("规范化后运单号重复，请更正原始记录");
                if(rows(rs).stream().noneMatch(v->date.compareTo(s(v,"from"))>=0&&date.compareTo(s(v,"through"))<=0))
                    throw new IllegalArgumentException("交运日期没有生效费率");
                ss.addObject().put("trackingId",r.get(0)).put("carrierId",carrier).put("shipDate",date).put("scaleGrams",number(r,2,1))
                  .put("lengthCm",number(r,3,1)).put("widthCm",number(r,4,1)).put("heightCm",number(r,5,1))
                  .put("remoteAreaAuthorized",flag(r.get(6))).put("status",flag(r.get(7))?"LABEL_CANCELLED_BEFORE_HANDOVER":"HANDED_OVER");
            }
            where="账单表";
            for(var r:records("bills",bills)){
                where="账单表第 "+(r.getRecordNumber()+1)+" 行";
                String statement=r.get(0).strip(),line=r.get(1).strip(),code=r.get(3).strip();
                if(statement.isBlank()||line.isBlank()||!lineIds.add(line)||code.isBlank())throw new IllegalArgumentException("账单号、行号或费目无效，行号须全局唯一");
                if(!ids.contains(TrackingId.normalize(r.get(2))))unknown++;
                statements.computeIfAbsent(statement,id->bs.addObject().put("statementId",id).putArray("lines")).addObject()
                  .put("statementId",statement).put("lineId",line).put("trackingId",r.get(2)).put("chargeCode",code)
                  .put("reportedGrams",number(r,4,0)).put("amountCents",number(r,5,code.startsWith("CREDIT:")?Integer.MIN_VALUE:0));
            }
        }catch(RuntimeException e){throw new IllegalArgumentException(where+" · "+(e.getClass()==IllegalArgumentException.class?e.getMessage():"请检查日期、列数和整数格式"));}
        String body=write(data);
        String hash=AuditStore.hash(body.getBytes(StandardCharsets.UTF_8));
        if(confirmation.isBlank())return Map.of("hash",hash,"preview",rs.size()+" 个费率版本，"+ids.size()+" 票运单，"+lineIds.size()+" 条收费，"+unknown+" 条待匹配。首票 "+s(ss.get(0),"trackingId")+"，实重 "+s(ss.get(0),"scaleGrams")+" 克。");
        if(!confirmation.equals(hash))throw new IllegalArgumentException("内容已变更，请重新预览");
        return Map.of("id",store.importDataset(body,actor.getName()));
    }
}
