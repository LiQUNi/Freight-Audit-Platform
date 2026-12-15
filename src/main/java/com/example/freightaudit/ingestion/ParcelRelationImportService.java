package com.example.freightaudit.ingestion;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.contract.ContractTerms;
import com.example.freightaudit.reconciliation.*;
import com.example.freightaudit.security.*;
import com.example.freightaudit.web.WorkbookInput;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.apache.commons.csv.*;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * D02: ordinary CSV/XLSX warehouse and bill files become relation rows, then the
 * published contract version selected by the shipment date rates them. Preview and
 * confirmation stream the files row by row; no whole-batch list or cache is kept.
 */
@Service
public class ParcelRelationImportService {
    public static final String WAREHOUSE_HEADER="运单号,交运日期,实重克,长厘米,宽厘米,高厘米,允许偏远费,已取消";
    public static final String BILLS_HEADER="账单号,行号,运单号,费目,计费克,收费分";
    private static final long MAX_BYTES=50L*1024*1024;
    private static final int MAX_ROWS=100000, PAGE=200;
    private static final Set<String> FEES=Set.of("BASE","REMOTE","PEAK");

    private final ParcelRelationRepository relations;
    private final TenantAccess access;
    public ParcelRelationImportService(ParcelRelationRepository relations,TenantAccess access){
        this.relations=relations;this.access=access;
    }

    private record Version(UUID id,LocalDate from,LocalDate through,ContractTerms terms) {}
    private record Contracts(List<Version> usable,int skipped) {}
    private record WarehouseRow(int number,String raw,String normalized,LocalDate shipDate,int grams,
            int length,int width,int height,boolean remote,boolean cancelled) {}
    private record BillRow(int number,String statement,String line,String raw,String normalized,String fee,
            String kind,String reference,int grams,BigDecimal amount,boolean adjustment) {}

    public List<Map<String,Object>> contracts(){
        var tenant=access.current();
        return relations.inRead(tenant,()->{
            var out=new ArrayList<Map<String,Object>>();
            for(var row:relations.contracts(tenant)){
                var copy=new LinkedHashMap<String,Object>(row);
                copy.put("from_date",((java.sql.Date)row.get("from_date")).toLocalDate().toString());
                copy.put("through_date",((java.sql.Date)row.get("through_date")).toLocalDate().toString());
                out.add(copy);
            }
            return out;
        });
    }
    public List<Map<String,Object>> inputs(){
        var tenant=access.current();
        return relations.inRead(tenant,()->relations.inputs(tenant));
    }

    private Contracts versions(TenantContext tenant,String carrier,String contract){
        var usable=new ArrayList<Version>();
        int skipped=0;
        for(var row:relations.published(tenant,carrier,contract)){
            try{
                var terms=ContractTerms.parse(parse(row.get("terms").toString()));
                usable.add(new Version((UUID)row.get("id"),((java.sql.Date)row.get("start_date")).toLocalDate(),
                    ((java.sql.Date)row.get("end_date")).toLocalDate(),terms));
            }catch(RuntimeException unreadable){
                skipped++;
            }
        }
        return new Contracts(usable,skipped);
    }
    private static Version match(List<Version> versions,LocalDate date){
        var matches=versions.stream().filter(v->!date.isBefore(v.from())&&!date.isAfter(v.through())).toList();
        return matches.size()==1?matches.getFirst():null;
    }

    /* ---------- preview ---------- */

    public Map<String,Object> preview(String carrier,String contract,MultipartFile warehouse,MultipartFile bills){
        checkSelection(carrier,contract);
        var tenant=access.current();
        var contracts=relations.inRead(tenant,()->versions(tenant,carrier,contract));
        if(contracts.usable().isEmpty()&&contracts.skipped()==0)
            throw new IllegalArgumentException("未找到该承运商与合同编号的已发布合同，请先在合同发布页面完成送审和发布");
        var digest=digest(carrier,contract);
        var issues=new ArrayList<String>(List.of());
        if(contracts.skipped()>0)
            issues.add(contracts.skipped()+" 个已发布合同版本参数不完整，相关交运日期将转人工复算");
        var warehouseSamples=new ArrayList<Map<String,Object>>();
        var billSamples=new ArrayList<Map<String,Object>>();
        var trackings=new HashSet<String>();
        var counters=new int[6];
        scanWarehouse(warehouse,digest,issues,warehouseSamples,trackings,contracts.usable(),counters);
        scanBills(bills,digest,issues,billSamples,trackings,counters);
        String hash=HexFormat.of().formatHex(digest.digest());
        var out=new LinkedHashMap<String,Object>();
        out.put("hash",hash);
        out.put("shipments",counters[0]);
        out.put("charges",counters[1]);
        out.put("statements",counters[2]);
        out.put("adjustments",counters[3]);
        out.put("unknownTracking",counters[4]);
        out.put("uncoveredShipments",counters[5]);
        out.put("issues",issues);
        out.put("shipmentSamples",warehouseSamples);
        out.put("billSamples",billSamples);
        out.put("contracts",contracts.usable().stream().map(v->Map.of("id",v.id().toString(),"from",v.from().toString(),
            "through",v.through().toString(),"divisor",v.terms().divisor(),
            "peakBillingMode",v.terms().peakBillingMode())).toList());
        return out;
    }

    /* ---------- confirmation ---------- */

    public Map<String,Object> confirm(String name,String carrier,String contract,MultipartFile warehouse,
            MultipartFile bills,String confirmation){
        checkSelection(carrier,contract);
        if(name==null||name.isBlank()||name.length()>160)throw new IllegalArgumentException("请填写160字以内的版本名称");
        if(confirmation==null||confirmation.isBlank())throw new IllegalArgumentException("请先预览并核对来源行");
        var tenant=access.current();
        return relations.inWrite(tenant,()->{
            var contracts=versions(tenant,carrier,contract);
            if(contracts.usable().isEmpty()&&contracts.skipped()==0)
                throw new IllegalArgumentException("未找到该承运商与合同编号的已发布合同，请先在合同发布页面完成发布");
            var digest=digest(carrier,contract);
            var issues=new ArrayList<String>();
            var trackings=new HashSet<String>();
            var counters=new int[6];
            scanWarehouse(warehouse,digest,issues,new ArrayList<>(),trackings,contracts.usable(),counters);
            scanBills(bills,digest,issues,new ArrayList<>(),trackings,counters);
            String hash=HexFormat.of().formatHex(digest.digest());
            if(!confirmation.equals(hash))throw new IllegalArgumentException("内容已变更，请重新预览后再确认");
            UUID existing=relations.existingDataset(tenant,hash);
            if(existing!=null){
                UUID input=relations.inputForDataset(tenant,existing);
                if(input!=null)return Map.of("id",input,"duplicate",true);
            }
            String warehouseSha=sha256(warehouse),billsSha=sha256(bills);
            var manifest=MAPPER.createObjectNode().put("carrier",carrier).put("contract",contract).put("hash",hash);
            manifest.putObject("warehouse").put("sha256",warehouseSha).put("rows",counters[0]);
            manifest.putObject("bills").put("sha256",billsSha).put("charges",counters[1])
                .put("statements",counters[2]).put("adjustments",counters[3]);
            UUID dataset=relations.dataset(tenant,UUID.randomUUID(),name,hash,write(manifest),tenant.actor());
            UUID input=relations.inputForDataset(tenant,dataset);
            if(input==null)input=relations.insertInput(tenant,dataset,carrier,contract,tenant.actor());
            UUID run=relations.run(tenant,dataset,input,tenant.actor(),LocalDate.now(Clock.systemUTC()));
            UUID warehouseDoc=sourceDocument(tenant,"WAREHOUSE",warehouseSha,warehouse);
            UUID billsDoc=sourceDocument(tenant,"INVOICE",billsSha,bills);
            insertWarehouse(tenant,carrier,input,warehouseDoc,warehouse);
            insertBills(tenant,carrier,input,run,billsDoc,bills);
            rateAll(tenant,run,input);
            var totals=relations.totals(tenant,input,run);
            relations.completeRun(tenant,run,((Number)totals.get("shipments")).intValue(),totals);
            relations.publishInput(tenant,input);
            relations.event(tenant,"PARCEL_RELATION_IMPORT",input.toString(),Map.of("dataset",dataset.toString(),
                "run",run.toString(),"shipments",totals.get("shipments"),"charges",totals.get("charges"),
                "expectedTotal",totals.get("expected_total"),"eligibleTotal",totals.get("eligible_total")));
            return Map.of("id",input,"run",run,"duplicate",false);
        });
    }

    /* ---------- streaming scan (preview and confirmation) ---------- */

    private void scanWarehouse(MultipartFile file,MessageDigest digest,List<String> issues,
            List<Map<String,Object>> samples,Set<String> trackings,List<Version> versions,int[] counters){
        counters[0]=0;
        forEach(file,"运单表",WAREHOUSE_HEADER,(number,record)->{
            var row=warehouseRow(number,record);
            counters[0]++;
            if(counters[0]>MAX_ROWS)throw new IllegalArgumentException("运单表超过"+MAX_ROWS+"行，请拆分后导入");
            digest(digest,"warehouse",record);
            if(!trackings.add(row.normalized())){
                issues.add("第 "+number+" 行运单号规范化后重复，请更正原始记录");
                throw new IllegalArgumentException("运单表第 "+number+" 行 · 规范化后运单号重复，请更正原始记录");
            }
            if(row.cancelled())return;
            if(match(versions,row.shipDate())==null){
                counters[5]++;
                if(issues.size()<10)issues.add("第 "+number+" 行交运日期 "+row.shipDate()+" 没有唯一已发布合同版本，将转人工");
            }
            if(samples.size()<5)samples.add(Map.of("tracking",row.raw(),"normalized",row.normalized(),
                "shipDate",row.shipDate().toString(),"grams",row.grams()));
        });
    }
    private void scanBills(MultipartFile file,MessageDigest digest,List<String> issues,
            List<Map<String,Object>> samples,Set<String> trackings,int[] counters){
        counters[1]=0;
        var statements=new HashSet<String>();
        var lines=new HashSet<String>();
        forEach(file,"账单表",BILLS_HEADER,(number,record)->{
            var row=billRow(number,record);
            counters[1]++;
            if(counters[1]>MAX_ROWS)throw new IllegalArgumentException("账单表超过"+MAX_ROWS+"行，请拆分后导入");
            digest(digest,"bills",record);
            if(!lines.add(row.statement()+"\u0000"+row.line()))
                throw new IllegalArgumentException("账单表第 "+number+" 行 · 同一账单号下行号重复，请更正原始记录");
            statements.add(row.statement());
            if(row.adjustment())counters[3]++;else if(!trackings.contains(row.normalized())){
                counters[4]++;
                if(issues.size()<10)issues.add("第 "+number+" 行运单 "+row.raw().strip()+" 在运单表中不存在，将标记未知运单");
            }
            if(samples.size()<5)samples.add(Map.of("statement",row.statement(),"line",row.line(),
                "fee",row.fee(),"kind",row.kind(),"amount",row.amount().toPlainString(),
                "tracking",row.raw().strip()));
        });
        counters[2]=statements.size();
    }

    @FunctionalInterface private interface RowConsumer{void accept(int number,CSVRecord record)throws IOException;}

    private void forEach(MultipartFile file,String label,String header,RowConsumer consumer){
        if(file==null||file.isEmpty())throw new IllegalArgumentException("请上传"+label+"文件");
        if(file.getSize()>MAX_BYTES)throw new IllegalArgumentException(label+"超过50 MiB，请拆分后导入");
        try(var parser=CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setTrim(false).get()
                .parse(skipBom(reader(file)))){
            if(!parser.getHeaderNames().equals(List.of(header.split(","))))
                throw new IllegalArgumentException(label+"表头不正确，请使用下载的模板");
            for(var record:parser){
                if(!record.isConsistent())throw new IllegalArgumentException(label+"第 "+(record.getRecordNumber()+1)+" 行列数不匹配");
                try{consumer.accept((int)record.getRecordNumber()+1,record);}
                catch(IllegalArgumentException e){throw e;}
                catch(RuntimeException e){throw new IllegalArgumentException(label+"第 "+(record.getRecordNumber()+1)+" 行 · 请检查日期、整数和标记格式");}
                catch(IOException e){throw new UncheckedIOException(e);}
            }
        }catch(IOException e){throw new IllegalArgumentException("无法读取"+label+"，请检查文件格式");}
    }

    private WarehouseRow warehouseRow(int number,CSVRecord record){
        try{
            String raw=record.get(0);
            String normalized=TrackingId.normalize(raw);
            if(normalized.isEmpty())throw new IllegalArgumentException("运单号为空或格式无效");
            LocalDate date=LocalDate.parse(record.get(1).strip());
            return new WarehouseRow(number,raw,normalized,date,positive(record.get(2),"实重克"),
                positive(record.get(3),"长厘米"),positive(record.get(4),"宽厘米"),positive(record.get(5),"高厘米"),
                flag(record.get(6),"允许偏远费"),flag(record.get(7),"已取消"));
        }catch(IllegalArgumentException e){throw new IllegalArgumentException("运单表第 "+number+" 行 · "+e.getMessage());}
        catch(java.time.format.DateTimeParseException e){throw new IllegalArgumentException("运单表第 "+number+" 行 · 交运日期格式应为 YYYY-MM-DD");}
    }
    private BillRow billRow(int number,CSVRecord record){
        try{
            String statement=record.get(0).strip(),line=record.get(1).strip(),raw=record.get(2);
            String code=record.get(3).strip(),normalized=TrackingId.normalize(raw);
            if(statement.isEmpty()||statement.length()>80)throw new IllegalArgumentException("账单号为空或过长");
            if(line.isEmpty()||line.length()>160)throw new IllegalArgumentException("行号为空或过长");
            if(normalized.isEmpty())throw new IllegalArgumentException("运单号为空或格式无效");
            int cents=integer(record.get(5),"收费分");
            String fee=code,kind="ORIGINAL",reference="";
            boolean adjustment=code.startsWith("SUPPLEMENT:")||code.startsWith("CREDIT:");
            if(adjustment){
                kind=code.substring(0,code.indexOf(':'));
                reference=code.substring(code.indexOf(':')+1).strip();
                if(reference.isEmpty())throw new IllegalArgumentException("补收/冲销需写明原行号");
                fee="ADJUSTMENT";
                if(kind.equals("CREDIT")&&cents>=0)throw new IllegalArgumentException("冲销金额请填写负数");
                if(kind.equals("SUPPLEMENT")&&cents<=0)throw new IllegalArgumentException("补收金额请填写正数");
            }else{
                fee=code.toUpperCase(Locale.ROOT);
                if(fee.isEmpty()||fee.length()>80)throw new IllegalArgumentException("费目为空或过长");
                if(cents<0)throw new IllegalArgumentException("原始收费金额不能为负，冲销请使用 CREDIT:原行号");
            }
            return new BillRow(number,statement,line,raw,normalized,fee,kind,reference,nonNegative(record.get(4),"计费克"),
                BigDecimal.valueOf(cents).movePointLeft(2),adjustment);
        }catch(IllegalArgumentException e){throw new IllegalArgumentException("账单表第 "+number+" 行 · "+e.getMessage());}
    }

    /* ---------- relation inserts ---------- */

    private UUID sourceDocument(TenantContext tenant,String kind,String sha,MultipartFile file){
        try{return relations.sourceDocument(tenant,kind,sha,mediaType(file),filename(file),file.getSize(),tenant.actor(),file.getInputStream());}
        catch(IOException e){throw new UncheckedIOException(e);}
    }

    private void insertWarehouse(TenantContext tenant,String carrier,UUID input,UUID document,MultipartFile file){
        var contracts=versions(tenant,carrier,contractOf(tenant,input));
        forEach(file,"运单表",WAREHOUSE_HEADER,(number,record)->{
            var row=warehouseRow(number,record);
            UUID shipment=relations.shipment(tenant,carrier,row.normalized());
            var version=match(contracts.usable(),row.shipDate());
            relations.shipmentRevision(tenant,UUID.randomUUID(),input,shipment,row.raw(),row.shipDate(),
                BigDecimal.valueOf(row.grams()),BigDecimal.valueOf(row.length()),BigDecimal.valueOf(row.width()),
                BigDecimal.valueOf(row.height()),row.remote(),row.cancelled(),version==null?null:version.id(),
                document,"运单表第 "+number+" 行");
        });
    }
    private String contractOf(TenantContext tenant,UUID input){
        Map<String,Object> row=relations.input(tenant,input);
        return (String)row.get("contract_number");
    }

    private void insertBills(TenantContext tenant,String carrier,UUID input,UUID run,UUID document,MultipartFile file){
        var statements=new HashMap<String,UUID>();
        forEach(file,"账单表",BILLS_HEADER,(number,record)->{
            var row=billRow(number,record);
            UUID statement=statements.computeIfAbsent(row.statement(),key->relations.statement(tenant,carrier,key));
            UUID shipment=relations.findShipment(tenant,carrier,row.normalized());
            String anchor="账单表第 "+number+" 行";
            UUID line=relations.chargeLine(tenant,statement,row.line());
            var latest=relations.latestCharge(tenant,line);
            UUID charge;
            if(latest==null){
                charge=relations.chargeRevision(tenant,line,1,shipment,row.raw(),row.fee(),row.kind(),"CNY",row.amount(),document,anchor);
            }else{
                if(!same(latest,row,shipment))
                    throw new IllegalArgumentException("账单表第 "+number+" 行 · 收费行 "+row.statement()+"/"+row.line()
                        +" 已存在不同金额或费目，原始收费不可覆盖；补收/冲正请在后续调整批次处理");
                charge=(UUID)latest.get("id");
            }
            relations.inputCharge(tenant,input,charge);
            if(row.adjustment())relations.pendingAdjustment(tenant,charge,shipment,row.kind(),"CNY",
                "待关联原始收费行 "+row.reference()+"，净计费在调整批次确认");
            if(shipment==null){
                UUID assessment=relations.assessment(tenant,run,null,charge,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED",
                    "NEEDS_REVIEW","CNY",row.amount(),null);
                relations.finding(tenant,assessment,"UNKNOWN_SHIPMENT","找不到仓库交运记录，金额待核实","NEEDS_EVIDENCE");
            }
        });
    }
    private static boolean same(Map<String,Object> latest,BillRow row,UUID shipment){
        Object amount=latest.get("original_amount");
        return latest.get("fee_code").equals(row.fee())&&latest.get("line_kind").equals(row.kind())
            && amount instanceof BigDecimal value&&value.compareTo(row.amount())==0
            && Objects.equals(latest.get("shipment_id"),shipment);
    }

    /* ---------- deterministic recalculation ---------- */

    private void rateAll(TenantContext tenant,UUID run,UUID input){
        int offset=0;
        while(true){
            var rows=relations.shipmentPage(tenant,input,offset,PAGE);
            if(rows.isEmpty())break;
            var revisions=rows.stream().map(row->(UUID)row.get("revision_id")).toList();
            var shipments=rows.stream().map(row->(UUID)row.get("shipment_id")).toList();
            var charges=relations.chargesFor(tenant,input,shipments);
            var byShipment=new HashMap<UUID,List<Map<String,Object>>>();
            for(var charge:charges)byShipment.computeIfAbsent((UUID)charge.get("shipment_id"),key->new ArrayList<>()).add(charge);
            for(var row:rows)rateShipment(tenant,run,row,byShipment.getOrDefault((UUID)row.get("shipment_id"),List.of()));
            if(rows.size()<PAGE)break;
            offset+=PAGE;
        }
    }

    private void rateShipment(TenantContext tenant,UUID run,Map<String,Object> row,List<Map<String,Object>> charges){
        UUID revision=(UUID)row.get("revision_id");
        UUID tariff=(UUID)row.get("tariff_version_id");
        ContractTerms terms=tariff!=null&&row.get("terms")!=null?ContractTerms.parse(parse(row.get("terms").toString())):null;
        boolean cancelled="LABEL_CANCELLED_BEFORE_HANDOVER".equals(row.get("status"));
        var facts=new ParcelRating.Facts((BigDecimal)row.get("scale_grams"),(BigDecimal)row.get("length_cm"),
            (BigDecimal)row.get("width_cm"),(BigDecimal)row.get("height_cm"),
            Boolean.TRUE.equals(row.get("remote_authorized")),cancelled);
        ParcelRating.Result rating=terms==null?null:ParcelRating.rate(terms,facts);
        var expectedIds=new HashMap<String,UUID>();
        var expectedCents=new HashMap<String,Integer>();
        if(rating!=null)for(var obligation:rating.obligations()){
            UUID id=UUID.randomUUID();
            ((ObjectNode)obligation.formula()).put("tariffVersionId",tariff.toString());
            relations.expected(tenant,id,run,revision,tariff,obligation.feeCode(),
                BigDecimal.valueOf(obligation.amountCents()).movePointLeft(2),obligation.formula());
            expectedIds.put(obligation.feeCode(),id);
            expectedCents.put(obligation.feeCode(),obligation.amountCents());
        }
        var originals=new ArrayList<Map<String,Object>>();
        var adjustments=new ArrayList<Map<String,Object>>();
        for(var charge:charges){
            if("ORIGINAL".equals(charge.get("line_kind")))originals.add(charge);else adjustments.add(charge);
        }
        boolean pending=!adjustments.isEmpty();
        var seenFee=new HashSet<String>();
        for(var charge:originals){
            UUID chargeId=(UUID)charge.get("charge_revision_id");
            String code=((String)charge.get("fee_code")).toUpperCase(Locale.ROOT);
            BigDecimal net=(BigDecimal)charge.get("original_amount");
            if(!FEES.contains(code)){
                record(tenant,run,expectedIds.get(code),chargeId,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
                    net,null,"UNKNOWN_FEE_CODE","费目 "+code+" 未在合同映射中定义，需人工分类","NEEDS_EVIDENCE");
                continue;
            }
            if(cancelled){
                int billed=cents(net);
                if(billed==0){
                    record(tenant,run,null,chargeId,"RATED","VALID","MATCHED","INELIGIBLE",net,BigDecimal.ZERO.setScale(2),null,null,"CONFIRMED");
                }else{
                    record(tenant,run,null,chargeId,"RATED","VALID","OVERBILLED","ELIGIBLE",net,
                        BigDecimal.valueOf(billed).movePointLeft(2),"CHARGE_ON_CANCELLED_LABEL",
                        "交运前已取消标签，账单仍收取 "+ParcelRating.yuan(billed)+" 元","CONFIRMED");
                }
                continue;
            }
            if(code.equals("BASE")){
                if(!seenFee.add("BASE")){
                    record(tenant,run,null,chargeId,"UNRATEABLE","NEEDS_EVIDENCE","SUSPECTED_DUPLICATE","NEEDS_REVIEW",
                        net,null,"SUSPECTED_DUPLICATE","同一运单出现第二条基础费，核对原始凭证后再确认是否重复","NEEDS_EVIDENCE");
                    continue;
                }
            }
            if(pending){
                record(tenant,run,expectedIds.get(code),chargeId,"RATED","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
                    net,null,"ADJUSTMENT_PENDING","该运单存在待关联的补收/冲销，净计费待调整批次确认","NEEDS_EVIDENCE");
                continue;
            }
            if(rating==null){
                record(tenant,run,null,chargeId,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
                    net,null,"NO_CONTRACT_VERSION","交运日期没有唯一已发布合同版本，请补齐合同后再复算","NEEDS_EVIDENCE");
                continue;
            }
            if(code.equals("PEAK")&&ContractTerms.PEAK_BUNDLED.equals(terms.peakBillingMode())){
                record(tenant,run,expectedIds.get("PEAK"),chargeId,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
                    net,null,"PEAK_MODE_MISMATCH","合同约定旺季费并入基础费，账单却单列旺季费，需核对映射","NEEDS_EVIDENCE");
                continue;
            }
            int billed=cents(net);
            int expected=expectedCents.getOrDefault(code,0);
            int diff=billed-expected;
            BigDecimal difference=BigDecimal.valueOf(diff).movePointLeft(2);
            String conclusion=diff==0?"MATCHED":diff>0?"OVERBILLED":"UNDERBILLED";
            String eligibility=diff>0?"ELIGIBLE":"INELIGIBLE";
            String finding=null,reason=null;
            if(diff!=0){
                finding=code+"_"+(diff>0?"OVERBILLED":"UNDERBILLED");
                reason="账单 "+ParcelRating.yuan(billed)+" 元，合同应收 "+ParcelRating.yuan(expected)
                    +" 元，差额 "+ParcelRating.yuan(Math.abs(diff))+" 元";
            }
            if(code.equals("REMOTE")&&expected==0&&diff>0){
                finding="UNAUTHORIZED_SURCHARGE";
                reason="交运记录未确认偏远授权或合同未允许收取偏远费，账单列支 "+ParcelRating.yuan(billed)+" 元";
            }
            record(tenant,run,expectedIds.get(code),chargeId,"RATED","VALID",conclusion,eligibility,net,difference,
                finding,reason,"CONFIRMED");
        }
        for(var charge:adjustments){
            UUID chargeId=(UUID)charge.get("charge_revision_id");
            record(tenant,run,null,chargeId,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
                (BigDecimal)charge.get("original_amount"),null,"ADJUSTMENT_PENDING",
                "补收/冲销行待关联原始收费行，净计费在调整批次确认","NEEDS_EVIDENCE");
        }
        if(rating!=null&&!cancelled&&!seenFee.contains("BASE")&&expectedIds.containsKey("BASE")){
            record(tenant,run,expectedIds.get("BASE"),null,"RATED","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
                null,null,"MISSING_BASE_CHARGE","已交运但账单缺少基础费，预期 "
                    +ParcelRating.yuan(expectedCents.get("BASE"))+" 元","NEEDS_EVIDENCE");
        }
    }

    private void record(TenantContext tenant,UUID run,UUID expected,UUID charge,String calculation,String quality,
            String conclusion,String eligibility,BigDecimal net,BigDecimal difference,String code,String reason,String evidence){
        UUID assessment=relations.assessment(tenant,run,expected,charge,calculation,quality,conclusion,eligibility,"CNY",net,difference);
        if(code!=null)relations.finding(tenant,assessment,code,reason,evidence);
    }

    /* ---------- detail ---------- */

    public Map<String,Object> detail(UUID input,int offset,int limit){
        if(offset<0||limit<1||limit>200)throw new IllegalArgumentException("分页范围无效");
        var tenant=access.current();
        return relations.inRead(tenant,()->{
            var head=relations.input(tenant,input);
            UUID run=head.get("run_id")==null?null:(UUID)head.get("run_id");
            var contracts=new ArrayList<Map<String,Object>>();
            for(var row:relations.usedContracts(tenant,input)){
                var version=new LinkedHashMap<String,Object>(row);
                version.put("start_date",((java.sql.Date)row.get("start_date")).toLocalDate().toString());
                version.put("end_date",((java.sql.Date)row.get("end_date")).toLocalDate().toString());
                contracts.add(version);
            }
            var totals=run==null?new LinkedHashMap<String,Object>():new LinkedHashMap<>(relations.totals(tenant,input,run));
            var rows=relations.shipmentPage(tenant,input,offset,limit);
            var revisions=rows.stream().map(row->(UUID)row.get("revision_id")).toList();
            var shipments=rows.stream().map(row->(UUID)row.get("shipment_id")).toList();
            var expected=relations.expectedFor(tenant,run,revisions);
            var charges=relations.chargesFor(tenant,input,shipments);
            var assessments=relations.assessmentsFor(tenant,run,revisions,shipments);
            var findings=relations.findingsFor(tenant,assessments.stream().map(a->(UUID)a.get("id")).toList());
            var findingsByAssessment=new HashMap<UUID,List<Map<String,Object>>>();
            for(var finding:findings)findingsByAssessment.computeIfAbsent((UUID)finding.get("assessment_id"),
                key->new ArrayList<>()).add(finding);
            for(var assessment:assessments)assessment.put("findings",
                findingsByAssessment.getOrDefault((UUID)assessment.get("id"),List.of()));
            var expectedByRevision=new HashMap<UUID,List<Map<String,Object>>>();
            for(var item:expected)expectedByRevision.computeIfAbsent((UUID)item.get("shipment_revision_id"),
                key->new ArrayList<>()).add(item);
            var chargesByShipment=new HashMap<UUID,List<Map<String,Object>>>();
            for(var charge:charges)chargesByShipment.computeIfAbsent((UUID)charge.get("shipment_id"),
                key->new ArrayList<>()).add(charge);
            var assessmentsByCharge=new HashMap<UUID,List<Map<String,Object>>>();
            var assessmentsByExpected=new HashMap<UUID,List<Map<String,Object>>>();
            for(var assessment:assessments){
                if(assessment.get("charge_revision_id")!=null)
                    assessmentsByCharge.computeIfAbsent((UUID)assessment.get("charge_revision_id"),key->new ArrayList<>()).add(assessment);
                if(assessment.get("expected_charge_id")!=null)
                    assessmentsByExpected.computeIfAbsent((UUID)assessment.get("expected_charge_id"),key->new ArrayList<>()).add(assessment);
            }
            var outRows=new ArrayList<Map<String,Object>>();
            for(var row:rows){
                UUID revision=(UUID)row.get("revision_id");
                var item=new LinkedHashMap<String,Object>();
                item.put("tracking",row.get("tracking_normalized"));
                item.put("originalTracking",row.get("original_tracking"));
                item.put("shipDate",((java.sql.Date)row.get("ship_date")).toLocalDate().toString());
                item.put("status",row.get("status"));
                item.put("remoteAuthorized",row.get("remote_authorized"));
                item.put("scaleGrams",row.get("scale_grams"));
                item.put("lengthCm",row.get("length_cm"));
                item.put("widthCm",row.get("width_cm"));
                item.put("heightCm",row.get("height_cm"));
                item.put("contract",row.get("tariff_version_id")==null?null:Map.of(
                    "id",row.get("tariff_version_id").toString(),"from",row.get("start_date").toString(),
                    "through",row.get("end_date").toString()));
                ContractTerms terms=row.get("terms")==null?null:ContractTerms.parse(parse(row.get("terms").toString()));
                if(terms!=null){
                    var rating=ParcelRating.rate(terms,new ParcelRating.Facts((BigDecimal)row.get("scale_grams"),
                        (BigDecimal)row.get("length_cm"),(BigDecimal)row.get("width_cm"),(BigDecimal)row.get("height_cm"),
                        Boolean.TRUE.equals(row.get("remote_authorized")),
                        "LABEL_CANCELLED_BEFORE_HANDOVER".equals(row.get("status"))));
                    item.put("dimensionalGrams",rating.dimensionalGrams());
                    item.put("chargeableGrams",rating.chargeableGrams());
                    item.put("formula",rating.text());
                }
                item.put("expected",expectedByRevision.getOrDefault(revision,List.of()));
                var attached=new ArrayList<Map<String,Object>>();
                for(var charge:chargesByShipment.getOrDefault((UUID)row.get("shipment_id"),List.of())){
                    var copy=new LinkedHashMap<>(charge);
                    copy.put("assessments",assessmentsByCharge.getOrDefault((UUID)charge.get("charge_revision_id"),List.of()));
                    attached.add(copy);
                }
                item.put("charges",attached);
                var missing=new ArrayList<Map<String,Object>>();
                for(var obligation:expectedByRevision.getOrDefault(revision,List.of())){
                    for(var assessment:assessmentsByExpected.getOrDefault((UUID)obligation.get("id"),List.of()))
                        if(assessment.get("charge_revision_id")==null)missing.add(assessment);
                }
                item.put("missingBase",missing);
                outRows.add(item);
            }
            var unmatched=relations.unmatchedCharges(tenant,input);
            var unmatchedIds=unmatched.stream().map(charge->(UUID)charge.get("charge_revision_id")).toList();
            var unmatchedFindings=new HashMap<UUID,List<Map<String,Object>>>();
            if(!unmatchedIds.isEmpty()){
                var found=relations.assessmentsForCharges(tenant,run,unmatchedIds);
                var ids=found.stream().map(a->(UUID)a.get("id")).toList();
                for(var finding:relations.findingsFor(tenant,ids))
                    unmatchedFindings.computeIfAbsent((UUID)finding.get("assessment_id"),key->new ArrayList<>()).add(finding);
                for(var charge:unmatched)
                    charge.put("assessments",found.stream()
                        .filter(a->Objects.equals(a.get("charge_revision_id"),charge.get("charge_revision_id")))
                        .peek(a->a.put("findings",unmatchedFindings.getOrDefault((UUID)a.get("id"),List.of()))).toList());
            }
            var out=new LinkedHashMap<String,Object>();
            out.put("input",head);out.put("contracts",contracts);out.put("totals",totals);
            out.put("rows",outRows);out.put("unmatched",unmatched);
            out.put("offset",offset);out.put("limit",limit);
            out.put("total",totals.getOrDefault("shipments",0));
            return out;
        });
    }

    /* ---------- helpers ---------- */

    private static void checkSelection(String carrier,String contract){
        if(carrier==null||!carrier.matches("[a-zA-Z0-9_-]{1,80}"))throw new IllegalArgumentException("请选择或填写有效的承运商编号");
        if(contract==null||contract.isBlank()||contract.length()>80)throw new IllegalArgumentException("请填写合同业务号");
    }
    private static MessageDigest digest(String carrier,String contract){
        var digest=sha();
        digest.update(("relations\n"+carrier+"\n"+contract+"\n").getBytes(StandardCharsets.UTF_8));
        return digest;
    }
    private static void digest(MessageDigest digest,String kind,CSVRecord record){
        var line=new StringBuilder(kind).append('\u0001');
        for(int i=0;i<record.size();i++)line.append(record.get(i)==null?"":record.get(i)).append('\u0001');
        digest.update(line.append('\n').toString().getBytes(StandardCharsets.UTF_8));
    }
    private static MessageDigest sha(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    private static String sha256(MultipartFile file){
        try(var input=file.getInputStream()){
            var digest=sha();var buffer=new byte[8192];int read;
            while((read=input.read(buffer))!=-1)digest.update(buffer,0,read);
            return HexFormat.of().formatHex(digest.digest());
        }catch(IOException e){throw new IllegalArgumentException("无法读取上传文件");}
    }
    private static Reader reader(MultipartFile file)throws IOException{
        String name=filename(file).toLowerCase(Locale.ROOT);
        if(name.endsWith(".csv"))return new InputStreamReader(file.getInputStream(),StandardCharsets.UTF_8);
        if(name.endsWith(".xlsx"))return new StringReader(WorkbookInput.csv(file));
        throw new IllegalArgumentException("只支持 CSV 或 XLSX 文件");
    }
    private static Reader skipBom(Reader reader)throws IOException{
        var push=new PushbackReader(reader,1);
        int first=push.read();
        if(first!=-1&&first!='\uFEFF')push.unread(first);
        return push;
    }
    private static String filename(MultipartFile file){return Objects.toString(file.getOriginalFilename(),"");}
    private static String mediaType(MultipartFile file){
        return filename(file).toLowerCase(Locale.ROOT).endsWith(".xlsx")
            ?"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet":"text/csv";
    }
    private static int positive(String value,String label){
        int number=integer(value,label);
        if(number<1)throw new IllegalArgumentException(label+"必须为正整数");
        return number;
    }
    private static int nonNegative(String value,String label){
        int number=integer(value,label);
        if(number<0)throw new IllegalArgumentException(label+"不能为负");
        return number;
    }
    private static int integer(String value,String label){
        try{return Integer.parseInt(value==null?"":value.strip());}
        catch(NumberFormatException e){throw new IllegalArgumentException(label+"必须为整数");}
    }
    private static boolean flag(String value,String label){
        String text=value==null?"":value.strip();
        if(!Set.of("是","否").contains(text))throw new IllegalArgumentException(label+"请填写是或否");
        return text.equals("是");
    }
    private static int cents(BigDecimal yuan){
        return yuan.setScale(2,RoundingMode.UNNECESSARY).movePointRight(2).intValueExact();
    }
}
