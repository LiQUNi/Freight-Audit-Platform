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
import java.util.concurrent.TimeUnit;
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
    /** D09: fixed chunk size; a chunk is one transaction that also advances the checkpoint. */
    public static final int CHUNK=500, LEASE_SECONDS=600;
    public static final String IMPLEMENTATION="parcel-relations-chunked-3";
    private static final long MAX_BYTES=50L*1024*1024;
    private static final int MAX_ROWS=100000, MAX_CHARGES=400000, PAGE=200;
    /** P1: source rows are written in bounded batches; the workbook is still parsed once per pass. */
    private static final int IMPORT_BATCH=5000;
    private static final Set<String> FEES=Set.of("BASE","REMOTE","PEAK");

    private final ParcelRelationRepository relations;
    private final TenantAccess access;
    private final AlertRepository alerts;
    private final ReconciliationDispatchRepository dispatch;
    private final AuditFailpoint failpoint;
    private final ReconciliationMetrics metrics;
    private final int leaseSeconds;
    /** C2：关系列表只读走 audit；预览/确认/复算随 D 批迁移。 */
    private final com.example.freightaudit.auditremote.AuditServiceClient audit;
    private final com.example.freightaudit.auditremote.AuditReplies auditReplies;
    /** P1: contract terms are parsed once per run, not once per 500-row chunk. */
    private final ThreadLocal<Map<UUID,ContractTerms>> runTerms=new ThreadLocal<>();
    public ParcelRelationImportService(ParcelRelationRepository relations,TenantAccess access,AlertRepository alerts){
        this(relations,access,alerts,null,AuditFailpoint.NONE,null,LEASE_SECONDS,null,null,false);
    }
    public ParcelRelationImportService(ParcelRelationRepository relations,TenantAccess access,AlertRepository alerts,ReconciliationDispatchRepository dispatch){
        this(relations,access,alerts,dispatch,AuditFailpoint.NONE,null,LEASE_SECONDS,null,null,false);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public ParcelRelationImportService(ParcelRelationRepository relations,TenantAccess access,AlertRepository alerts,
            ReconciliationDispatchRepository dispatch,AuditFailpoint failpoint,ReconciliationMetrics metrics,
            @org.springframework.beans.factory.annotation.Value("${audit.reconciliation.lease-seconds:600}") int leaseSeconds,
            com.example.freightaudit.auditremote.AuditServiceClient audit,
            com.example.freightaudit.auditremote.AuditReplies auditReplies,
            @org.springframework.beans.factory.annotation.Value("${audit.remote.enabled:false}") boolean auditRemoteEnabled){
        if(leaseSeconds<1||leaseSeconds>3600)throw new IllegalArgumentException("复算租约时长无效");
        this.relations=relations;this.access=access;this.alerts=alerts;this.dispatch=dispatch;
        this.failpoint=failpoint==null?AuditFailpoint.NONE:failpoint;this.metrics=metrics;this.leaseSeconds=leaseSeconds;
        this.audit=auditRemoteEnabled?audit:null;this.auditReplies=auditReplies;
    }
    private boolean auditRemote(){return audit!=null&&audit.enabled();}
    /** D：预览/确认的原始文件按字节转发；摘要由 audit 校验（同规范串）。 */
    private static com.example.freightaudit.auditremote.AuditServiceClient.Part part(String name,MultipartFile file){
        try{
            String filename=Objects.toString(file.getOriginalFilename(),name+".csv");
            String media=filename.toLowerCase(Locale.ROOT).endsWith(".xlsx")
                ?"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet":"text/csv";
            return new com.example.freightaudit.auditremote.AuditServiceClient.Part(name,filename,media,file.getBytes());
        }catch(IOException failure){throw new IllegalArgumentException("无法读取上传文件");}
    }

    private record Version(UUID id,LocalDate from,LocalDate through,ContractTerms terms) {}
    private record Contracts(List<Version> usable,int skipped) {}
    private record WarehouseRow(int number,String raw,String normalized,LocalDate shipDate,int grams,
            int length,int width,int height,boolean remote,boolean cancelled) {}
    record BillRow(int number,String statement,String line,String raw,String normalized,String fee,
            String kind,String reference,int grams,BigDecimal amount,boolean adjustment) {}

    public List<Map<String,Object>> contracts(){
        if(auditRemote())return auditReplies.list(audit.relationContracts(access.current()));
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
        if(auditRemote())return auditReplies.list(audit.relations(access.current()));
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
        if(auditRemote())return auditReplies.object(audit.relationsPreview(access.current(),carrier,contract,
            part("warehouse",warehouse),part("bills",bills)));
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
        if(auditRemote()){
            checkSelection(carrier,contract);
            if(name==null||name.isBlank()||name.length()>160)throw new IllegalArgumentException("请填写160字以内的版本名称");
            if(confirmation==null||confirmation.isBlank())throw new IllegalArgumentException("请先预览并核对来源行");
            return auditReplies.object(audit.relationsConfirm(access.current(),name,carrier,contract,
                part("warehouse",warehouse),part("bills",bills),confirmation));
        }
        checkSelection(carrier,contract);
        if(name==null||name.isBlank()||name.length()>160)throw new IllegalArgumentException("请填写160字以内的版本名称");
        if(confirmation==null||confirmation.isBlank())throw new IllegalArgumentException("请先预览并核对来源行");
        var tenant=access.current();
        var prepared=relations.inWrite(tenant,()->{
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
            UUID input=existing==null?null:relations.inputForDataset(tenant,existing);
            if(input!=null)return reusePrepared(tenant,input);
            String warehouseSha=sha256(warehouse),billsSha=sha256(bills);
            var manifest=MAPPER.createObjectNode().put("carrier",carrier).put("contract",contract).put("hash",hash);
            manifest.putObject("warehouse").put("sha256",warehouseSha).put("rows",counters[0]);
            manifest.putObject("bills").put("sha256",billsSha).put("charges",counters[1])
                .put("statements",counters[2]).put("adjustments",counters[3]);
            UUID dataset=relations.dataset(tenant,UUID.randomUUID(),name,hash,write(manifest),tenant.actor());
            UUID created=relations.inputForDataset(tenant,dataset);
            if(created!=null)return reusePrepared(tenant,created);
            created=relations.insertInput(tenant,dataset,carrier,contract,tenant.actor());
            UUID warehouseDoc=sourceDocument(tenant,"WAREHOUSE",warehouseSha,warehouse);
            UUID billsDoc=sourceDocument(tenant,"INVOICE",billsSha,bills);
            insertWarehouse(tenant,carrier,created,warehouseDoc,warehouse);
            UUID run=prepareRun(tenant,created,false,"IMPORT");
            insertBills(tenant,carrier,created,run,billsDoc,bills);
            freezeAndDispatch(tenant,run,"IMPORT");
            return new Prepared(created,run,false,"QUEUED");
        });
        if(prepared.duplicate())return Map.of("id",prepared.input(),"duplicate",true);
        // The import transaction holds the confirmed source rows; rating runs in
        // separate chunk transactions after it, so a failure never publishes half a batch.
        if(dispatch==null)executeRun(tenant,prepared.input(),prepared.run());
        return Map.of("id",prepared.input(),"run",prepared.run(),"duplicate",false,"status",dispatch==null?"COMPLETED":prepared.status());
    }
    private record Prepared(UUID input,UUID run,boolean duplicate,String status) {}
    private Prepared reusePrepared(TenantContext tenant,UUID input){
        relations.lockInput(tenant,input);
        var head=relations.input(tenant,input);
        if("PUBLISHED".equals(head.get("status")))return new Prepared(input,null,true,"COMPLETED");
        UUID run=prepareRun(tenant,input);
        return new Prepared(input,run,false,Objects.toString(relations.run(tenant,run).get("status"),"QUEUED"));
    }

    /* ---------- chunked run lifecycle (D09) ---------- */

    /** Creates or joins a queued run with the fixed input/contract/implementation digest. */
    UUID prepareRun(TenantContext tenant,UUID input){
        return prepareRun(tenant,input,true);
    }
    UUID prepareRun(TenantContext tenant,UUID input,boolean sourcesComplete){
        return prepareRun(tenant,input,sourcesComplete,"RECALCULATE");
    }
    UUID prepareRun(TenantContext tenant,UUID input,boolean sourcesComplete,String kind){
        relations.lockInput(tenant,input);
        var head=relations.input(tenant,input);
        UUID dataset=(UUID)head.get("dataset_id");
        var contracts=versions(tenant,String.valueOf(head.get("carrier")),String.valueOf(head.get("contract_number")));
        String inputDigest=inputDigest(String.valueOf(head.get("sha256")),String.valueOf(head.get("carrier")),
            String.valueOf(head.get("contract_number")),contracts.usable());
        int total=relations.shipmentCount(tenant,input);
        UUID run=relations.startRun(tenant,dataset,input,tenant.actor(),LocalDate.now(Clock.systemUTC()),
            inputDigest,IMPLEMENTATION,total,kind);
        if(sourcesComplete)freezeAndDispatch(tenant,run,kind);
        return run;
    }
    void freezeAndDispatch(TenantContext tenant,UUID run,String kind){
        relations.freezeRunInput(tenant,run);
        if(dispatch!=null)dispatch.request(tenant,run,kind);
    }
    void executePrepared(TenantContext tenant,UUID input,UUID run){
        if(dispatch==null)executeRun(tenant,input,run);
    }
    /**
     * Runs or resumes the chunks of one run. Each chunk commits its assessments and the
     * checkpoint together; only the generation that owns the lease can commit.
     */
    void executeRun(TenantContext tenant,UUID input,UUID run){
        executeRun(tenant,input,run,null);
    }
    void executeRun(TenantContext tenant,UUID input,UUID run,String requestedKind){
        String owner=executor();
        final String kind;
        try{
        kind=relations.inRead(tenant,()->{
            var head=relations.run(tenant,run);
            if(head==null)throw new IllegalArgumentException("批次不存在");
            if(!input.equals(head.get("input_revision_id")))throw new IllegalArgumentException("批次与输入不匹配");
            return requestedKind!=null?requestedKind:Objects.toString(head.get("request_kind"),"");
        });
        access.requireReconciliation(tenant,kind);
        }catch(org.springframework.security.access.AccessDeniedException denied){
            if(requestedKind==null)relations.rejectQueuedAuthorization(tenant,input,run);
            throw denied;
        }
        var claim=relations.claim(tenant,run,owner,leaseSeconds,kind);
        if(claim==null){
            var current=relations.run(tenant,run);
            String status=current==null?"":String.valueOf(current.get("status"));
            if("COMPLETED".equals(status)||"CANCELLED".equals(status))
                throw new IllegalArgumentException("该批次已结束，不能继续执行");
            throw new IllegalStateException("该批次正在由其他执行者处理，请稍后刷新；释放租约后可继续");
        }
        long token=((Number)claim.get("token")).longValue();
        String manifestDigest=(String)claim.get("manifestDigest");
        int offset=((Number)claim.get("offset")).intValue(),total=((Number)claim.get("total")).intValue();
        var previousTerms=runTerms.get();
        runTerms.set(new HashMap<>());
        try{
            int chunks=0;
            while(true){
                final int from=offset;
                // Hold outside the chunk transaction so a second worker can contend for an expired lease.
                if(chunks==0)failpoint.hold("HOLD_IN_CHUNK");
                long chunkStarted=System.nanoTime();
                var step=relations.inExecution(tenant,leaseSeconds,()->{
                    relations.lockInput(tenant,input);
                    var locked=relations.lockRun(tenant,run);
                    access.requireReconciliation(tenant,kind);
                    requireExecution(locked,token,owner,manifestDigest);
                    if(Boolean.TRUE.equals(locked.get("cancel_requested"))){
                        if(relations.cancelConfirmed(tenant,run,token,owner,"用户取消，未发布半批结果")!=1)throw new FencingLost();
                        relations.event(tenant,"PARCEL_RELATION_RUN_CANCELLED",run.toString(),
                            Map.of("input",input.toString(),"offset",from));
                        return new Step(true,from,true);
                    }
                    int rated=rateChunk(tenant,run,input,from,CHUNK);
                    access.requireReconciliation(tenant,kind);
                    int next=from+rated;
                    if(next>total||(rated==0&&next<total))
                        throw new IllegalStateException("输入票数与检查点不一致，请重新复算");
                    boolean done=next==total;
                    if(relations.commitChunk(tenant,run,token,owner,next,next,leaseSeconds)!=1)throw new FencingLost();
                    return new Step(false,next,done);
                });
                if(metrics!=null)metrics.chunkDuration(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-chunkStarted));
                chunks++;
                failpoint.halt("HALT_AFTER_CHUNK_"+chunks);
                if(step.cancelled())return;
                offset=step.offset();
                if(step.done())break;
            }
            final int finalOffset=offset;
            failpoint.hold("HOLD_BEFORE_FINAL_PUBLISH");
            relations.inExecution(tenant,leaseSeconds,()->{
                relations.lockInput(tenant,input);
                var locked=relations.lockRun(tenant,run);
                access.requireReconciliation(tenant,kind);
                requireExecution(locked,token,owner,manifestDigest);
                if(Boolean.TRUE.equals(locked.get("cancel_requested"))){
                    if(relations.cancelConfirmed(tenant,run,token,owner,"用户取消，未发布半批结果")!=1)throw new FencingLost();
                    relations.event(tenant,"PARCEL_RELATION_RUN_CANCELLED",run.toString(),
                        Map.of("input",input.toString(),"offset",finalOffset));
                    return null;
                }
                relations.verifyRunInput(tenant,run);
                var totals=new LinkedHashMap<>(relations.totals(tenant,input,run));
                totals.put("contracts",relations.usedContractIds(tenant,input));
                totals.put("resultDigest",relations.resultDigest(tenant,run));
                totals.put("inputDigest",locked.get("input_digest"));
                totals.put("implementation",IMPLEMENTATION);
                int completed=((Number)totals.get("shipments")).intValue();
                access.requireReconciliation(tenant,kind);
                if(finalOffset!=total||completed!=total)throw new IllegalStateException("输入票数与检查点不一致，请重新复算");
                if(relations.completeRun(tenant,run,token,owner,input,completed,totals)!=1)throw new FencingLost();
                relations.event(tenant,"PARCEL_RELATION_RUN_COMPLETED",run.toString(),Map.of("input",input.toString(),
                    "shipments",completed,"expectedTotal",totals.get("expected_total"),
                    "eligibleTotal",totals.get("eligible_total"),"resultDigest",totals.get("resultDigest")));
                if(alerts!=null)alerts.resolveByBusiness(tenant,input.toString(),"RUN_");
                return null;
            });
        }catch(FencingLost lost){
            if(metrics!=null)metrics.leaseLost(run);
            throw new ExecutionLostException();
        }catch(org.springframework.security.access.AccessDeniedException denied){
            relations.failRevokedRun(tenant,run,token,owner);
            throw denied;
        }catch(RuntimeException failure){
            String reason=classify(failure);
            int[] marked=new int[1];
            final int checkpoint=offset;
            relations.inWrite(tenant,()->{
                marked[0]=relations.failRun(tenant,run,token,owner,reason);
                if(marked[0]==1)
                    relations.event(tenant,"PARCEL_RELATION_RUN_FAILED",run.toString(),
                        Map.of("input",input.toString(),"reason",reason));
                if(marked[0]==1&&alerts!=null)
                    alerts.raise(tenant,"RUN",input.toString(),"RUN_FAILED","CRITICAL",reason,
                        Map.of("run",run.toString(),"checkpoint",checkpoint));
                return null;
            });
            throw failure instanceof IllegalStateException state?state:new IllegalStateException(reason,failure);
        }finally{
            if(previousTerms==null)runTerms.remove();else runTerms.set(previousTerms);
        }
    }
    private static void requireExecution(Map<String,Object> locked,long token,String owner,String manifestDigest){
        if(!String.valueOf(token).equals(String.valueOf(locked.get("fencing_token")))
            ||!"RUNNING".equals(locked.get("status"))||!owner.equals(locked.get("lease_owner"))
            ||!Boolean.TRUE.equals(locked.get("lease_valid"))
            ||manifestDigest==null||!manifestDigest.equals(locked.get("manifest_digest")))throw new FencingLost();
    }
    private record Step(boolean cancelled,int offset,boolean done) {}
    private static final class FencingLost extends RuntimeException {
        FencingLost(){super("执行权已失效",null,false,false);}
    }
    /** The executor lost its fencing token; recovery, not this executor, decides the run outcome. */
    public static final class ExecutionLostException extends IllegalStateException {
        public ExecutionLostException(){super("该批次的执行权已被其他执行者接管，本次未写入任何结果，请刷新后查看");}
    }
    private static String executor(){
        return "run-"+ProcessHandle.current().pid()+"-"+UUID.randomUUID().toString().substring(0,8);
    }
    private static String classify(RuntimeException failure){
        if(failure instanceof IllegalArgumentException)return "数据不符合复算要求："+failure.getMessage();
        if(failure instanceof FencingLost)return "执行权已失效";
        return "复算执行失败："+failure.getClass().getSimpleName();
    }
    /** Continues a queued, interrupted or failed run from its durable checkpoint. */
    public Map<String,Object> resume(UUID run){
        if(auditRemote())return auditReplies.object(audit.resumeRun(access.current(),run));
        var tenant=access.current();
        var resume=relations.inWrite(tenant,()->{
            var head=relations.run(tenant,run);
            if(head==null)throw new IllegalArgumentException("批次不存在");
            UUID input=(UUID)head.get("input_revision_id");
            if(!IMPLEMENTATION.equals(String.valueOf(head.get("implementation_id"))))
                throw new IllegalArgumentException("实现版本已变化，不能沿用旧检查点；请重新复算");
            var contracts=versions(tenant,String.valueOf(head.get("carrier")),String.valueOf(head.get("contract_number")));
            String expected=inputDigest(String.valueOf(head.get("dataset_sha")),String.valueOf(head.get("carrier")),
                String.valueOf(head.get("contract_number")),contracts.usable());
            if(!expected.equals(String.valueOf(head.get("input_digest"))))
                throw new IllegalArgumentException("输入或合同版本已变化，不能沿用旧检查点；请重新复算");
            if(dispatch!=null)dispatch.request(tenant,run,"RESUME");
            return new Resume(run,input,dispatch==null?"COMPLETED":Objects.toString(relations.run(tenant,run).get("status"),"QUEUED"));
        });
        if(dispatch==null)executeRun(tenant,resume.input(),resume.run(),"RESUME");
        return Map.of("id",resume.input(),"run",resume.run(),"status",resume.status());
    }
    private record Resume(UUID run,UUID input,String status) {}
    /** Requests cancellation; a running batch flips to CANCELLED only after its chunk closes. */
    public Map<String,Object> cancel(UUID run){
        if(auditRemote())return auditReplies.object(audit.cancelRun(access.current(),run));
        var tenant=access.current();
        var result=relations.inWrite(tenant,()->{
            var state=relations.cancelRun(tenant,run);
            relations.event(tenant,"PARCEL_RELATION_RUN_CANCEL_REQUEST",run.toString(),Map.of("state",state.get("state")));
            return state;
        });
        return result;
    }
    /** Latest run state for the input page; results stay unpublished until COMPLETED. */
    public Map<String,Object> runStatus(UUID run){
        if(auditRemote())return auditReplies.object(audit.runStatus(access.current(),run));
        var tenant=access.current();
        return relations.inRead(tenant,()->{
            var head=relations.run(tenant,run);
            if(head==null)throw new IllegalArgumentException("批次不存在");
            var out=new LinkedHashMap<String,Object>();
            out.put("id",head.get("id"));out.put("status",head.get("status"));
            out.put("offset",head.get("chunk_offset"));out.put("total",head.get("total_units"));
            out.put("error",head.get("error"));out.put("cancelRequested",head.get("cancel_requested"));
            out.put("leaseOwner",head.get("lease_owner"));out.put("leaseExpiresAt",head.get("lease_expires_at"));
            out.put("input",head.get("input_revision_id"));
            return out;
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
            if(counters[1]>MAX_CHARGES)throw new IllegalArgumentException("账单表超过"+MAX_CHARGES+"行，请拆分后导入");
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
                catch(RuntimeException e){
                    for(Throwable cause=e;cause!=null;cause=cause.getCause())
                        if(cause instanceof java.sql.SQLException sql&&"P0206".equals(sql.getSQLState()))
                            throw new ConcurrentModificationException("相关输入正在复算，请待完成或取消后重试",e);
                    throw new IllegalArgumentException(label+"第 "+(record.getRecordNumber()+1)+" 行 · 请检查日期、整数和标记格式");
                }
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
        var buffer=new ArrayList<WarehouseRow>(IMPORT_BATCH);
        forEach(file,"运单表",WAREHOUSE_HEADER,(number,record)->{
            buffer.add(warehouseRow(number,record));
            if(buffer.size()>=IMPORT_BATCH){
                flushWarehouse(tenant,carrier,input,document,buffer,contracts);
                buffer.clear();
            }
        });
        if(!buffer.isEmpty())flushWarehouse(tenant,carrier,input,document,buffer,contracts);
    }
    /**
     * P1: resolves and creates the whole shipment batch in two set queries, then writes the
     * revisions in one JDBC batch. Round trips no longer grow with the row count.
     */
    private void flushWarehouse(TenantContext tenant,String carrier,UUID input,UUID document,
            List<WarehouseRow> buffer,Contracts contracts){
        var trackings=new LinkedHashSet<String>();
        for(var row:buffer)trackings.add(row.normalized());
        var shipments=relations.shipmentIds(tenant,carrier,trackings);
        var missing=new ArrayList<String>();
        for(var tracking:trackings)if(!shipments.containsKey(tracking))missing.add(tracking);
        if(!missing.isEmpty()){
            relations.insertShipments(tenant,carrier,missing);
            shipments.putAll(relations.shipmentIds(tenant,carrier,missing));
        }
        var revisions=new ArrayList<Object[]>(buffer.size());
        for(var row:buffer){
            UUID shipment=shipments.get(row.normalized());
            if(shipment==null)throw new IllegalStateException("运单主记录写入失败：运单表第 "+row.number()+" 行");
            var version=match(contracts.usable(),row.shipDate());
            revisions.add(new Object[]{UUID.randomUUID(),tenant.tenant(),input,shipment,row.normalized(),row.raw(),
                java.sql.Date.valueOf(row.shipDate()),BigDecimal.valueOf(row.grams()),BigDecimal.valueOf(row.length()),
                BigDecimal.valueOf(row.width()),BigDecimal.valueOf(row.height()),row.remote(),
                row.cancelled()?"LABEL_CANCELLED_BEFORE_HANDOVER":"HANDED_OVER",document,
                "运单表第 "+row.number()+" 行",version==null?null:version.id()});
        }
        relations.batchShipmentRevisions(tenant,revisions);
    }
    private String contractOf(TenantContext tenant,UUID input){
        Map<String,Object> row=relations.input(tenant,input);
        return (String)row.get("contract_number");
    }

    private void insertBills(TenantContext tenant,String carrier,UUID input,UUID run,UUID document,MultipartFile file){
        var buffer=new ArrayList<BillRow>(IMPORT_BATCH);
        forEach(file,"账单表",BILLS_HEADER,(number,record)->{
            buffer.add(billRow(number,record));
            if(buffer.size()>=IMPORT_BATCH){
                flushBills(tenant,carrier,input,run,document,buffer);
                buffer.clear();
            }
        });
        if(!buffer.isEmpty())flushBills(tenant,carrier,input,run,document,buffer);
    }
    /**
     * P1: statements, charge identities, latest revisions and shipment ids are resolved for
     * the whole batch first; the common first-import path then writes one revision per row in
     * a single JDBC batch. A changed revision still goes through the guarded single-row path.
     */
    private void flushBills(TenantContext tenant,String carrier,UUID input,UUID run,UUID document,List<BillRow> buffer){
        var numbers=new LinkedHashSet<String>();
        for(var row:buffer)numbers.add(row.statement());
        var statements=relations.statementIds(tenant,carrier,numbers);
        var missingStatements=new ArrayList<String>();
        for(var number:numbers)if(!statements.containsKey(number))missingStatements.add(number);
        if(!missingStatements.isEmpty()){
            relations.insertStatements(tenant,carrier,missingStatements);
            statements.putAll(relations.statementIds(tenant,carrier,missingStatements));
        }
        var pairs=new ArrayList<Object[]>();
        var pairKeys=new LinkedHashSet<String>();
        for(var row:buffer){
            UUID statement=statements.get(row.statement());
            if(pairKeys.add(statement+"\u0000"+row.line()))pairs.add(new Object[]{statement,row.line()});
        }
        var lines=relations.chargeLineIds(tenant,pairs);
        var missingPairs=new ArrayList<Object[]>();
        for(var pair:pairs)
            if(!lines.containsKey(pair[0]+"\u0000"+pair[1]))
                missingPairs.add(new Object[]{UUID.randomUUID(),tenant.tenant(),pair[0],pair[1]});
        if(!missingPairs.isEmpty()){
            relations.insertChargeLines(tenant,missingPairs);
            var requery=new ArrayList<Object[]>(missingPairs.size());
            for(var row:missingPairs)requery.add(new Object[]{row[2],row[3]});
            lines.putAll(relations.chargeLineIds(tenant,requery));
            for(var row:missingPairs){
                String key=row[2]+"\u0000"+row[3];
                if(!lines.containsKey(key))lines.put(key,relations.chargeLine(tenant,(UUID)row[2],String.valueOf(row[3])));
            }
        }
        var latest=relations.latestCharges(tenant,new LinkedHashSet<>(lines.values()));
        var trackings=new LinkedHashSet<String>();
        for(var row:buffer)trackings.add(row.normalized());
        var shipments=relations.shipmentIds(tenant,carrier,trackings);
        var revisions=new ArrayList<Object[]>();
        var inputCharges=new ArrayList<Object[]>();
        var adjustments=new ArrayList<Object[]>();
        var assessments=new ArrayList<Object[]>();
        var findings=new ArrayList<Object[]>();
        for(var row:buffer){
            UUID line=lines.get(statements.get(row.statement())+"\u0000"+row.line());
            UUID shipment=shipments.get(row.normalized());
            var previous=latest.get(line);
            UUID charge;
            if(previous==null){
                charge=UUID.randomUUID();
                revisions.add(new Object[]{charge,tenant.tenant(),line,1,shipment,row.raw(),row.fee(),row.kind(),
                    "CNY",row.amount(),document,"账单表第 "+row.number()+" 行"});
            }else{
                charge=reuseOrRevise(tenant,line,previous,row,shipment,row.number(),"账单表");
            }
            inputCharges.add(new Object[]{tenant.tenant(),input,charge});
            if(row.adjustment()){
                String refStatement=row.statement(),refLine=row.reference();
                int slash=row.reference().lastIndexOf('/');
                if(slash>0){
                    refStatement=row.reference().substring(0,slash);
                    refLine=row.reference().substring(slash+1);
                }
                adjustments.add(new Object[]{UUID.randomUUID(),tenant.tenant(),charge,row.kind(),shipment,"CNY",
                    "待关联原始收费行 "+row.reference()+"，净计费在调整批次确认",refStatement,refLine});
            }
            if(shipment==null){
                UUID assessment=UUID.randomUUID();
                assessments.add(new Object[]{assessment,tenant.tenant(),run,null,charge,"UNRATEABLE","NEEDS_EVIDENCE",
                    "UNMATCHED","NEEDS_REVIEW","CNY",row.amount(),null});
                findings.add(new Object[]{UUID.randomUUID(),tenant.tenant(),assessment,"UNKNOWN_SHIPMENT",
                    "找不到仓库交运记录，金额待核实","NEEDS_EVIDENCE"});
            }
        }
        relations.batchChargeRevisions(tenant,revisions);
        relations.batchInputCharges(tenant,inputCharges);
        relations.batchPendingAdjustments(tenant,adjustments);
        relations.batchAssessments(tenant,assessments);
        relations.batchFindings(tenant,findings);
    }

    /** Shared by the CSV/XLSX import and the confirmed PDF/image bill candidate. */
    void importBillRow(TenantContext tenant,String carrier,UUID input,UUID run,UUID document,BillRow row,UUID statement,String label){
        UUID shipment=relations.findShipment(tenant,carrier,row.normalized());
        String anchor=label+"第 "+row.number()+" 行";
        UUID line=relations.chargeLine(tenant,statement,row.line());
        var latest=relations.latestCharge(tenant,line);
        UUID charge=latest==null
            ?relations.chargeRevision(tenant,line,1,shipment,row.raw(),row.fee(),row.kind(),"CNY",row.amount(),document,anchor)
            :reuseOrRevise(tenant,line,latest,row,shipment,row.number(),label);
        relations.inputCharge(tenant,input,charge);
        if(row.adjustment()){
            String refStatement=row.statement(),refLine=row.reference();
            int slash=row.reference().lastIndexOf('/');
            if(slash>0){
                refStatement=row.reference().substring(0,slash);
                refLine=row.reference().substring(slash+1);
            }
            relations.pendingAdjustment(tenant,charge,shipment,row.kind(),"CNY",refStatement,refLine,
                "待关联原始收费行 "+row.reference()+"，净计费在调整批次确认");
        }
        if(shipment==null){
            UUID assessment=relations.assessment(tenant,run,null,charge,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED",
                "NEEDS_REVIEW","CNY",row.amount(),null);
            relations.finding(tenant,assessment,"UNKNOWN_SHIPMENT","找不到仓库交运记录，金额待核实","NEEDS_EVIDENCE");
        }
    }

    /**
     * The charge line is the stable business identity. A corrected amount or a shipment
     * that became known appends a revision; it never rewrites the earlier fact.
     */
    private UUID reuseOrRevise(TenantContext tenant,UUID line,Map<String,Object> latest,BillRow row,UUID shipment,int number,String label){
        String latestFee=String.valueOf(latest.get("fee_code")),latestKind=String.valueOf(latest.get("line_kind"));
        if(!latestFee.equals(row.fee())||!latestKind.equals(row.kind()))
            throw new IllegalArgumentException(label+"第 "+number+" 行 · 收费行 "+row.statement()+"/"+row.line()
                +" 已存在不同费目或收费类型，原始收费不可覆盖；请核对映射或人工处理");
        UUID latestShipment=(UUID)latest.get("shipment_id");
        if(latestShipment!=null&&shipment!=null&&!latestShipment.equals(shipment))
            throw new IllegalArgumentException(label+"第 "+number+" 行 · 同一收费行对应了不同运单，原始收费不可覆盖");
        UUID resolved=shipment!=null?shipment:latestShipment;
        BigDecimal amount=(BigDecimal)latest.get("original_amount");
        boolean sameAmount=amount.compareTo(row.amount())==0;
        if(sameAmount&&Objects.equals(resolved,latestShipment))return (UUID)latest.get("id");
        UUID revised=relations.reviseRevision(tenant,(UUID)latest.get("id"),resolved,row.amount());
        relations.event(tenant,"CHARGE_REVISION_APPENDED",revised.toString(),Map.of("line",line.toString(),
            "from",latest.get("id").toString(),"amount",row.amount().toPlainString(),
            "reason",sameAmount?"补齐运单关联":"金额更正"));
        return revised;
    }

    /* ---------- deterministic recalculation ---------- */

    /**
     * One bounded chunk of shipments. The caller owns the transaction, the lease and the
     * checkpoint update, so a chunk either commits together with its checkpoint or not at all.
     */
    int rateChunk(TenantContext tenant,UUID run,UUID input,int offset,int limit){
        var rows=relations.ratingPage(tenant,input,offset,limit);
        if(rows.isEmpty())return 0;
        var shipments=rows.stream().map(row->(UUID)row.get("shipment_id")).toList();
        var charges=relations.obligationChargesPage(tenant,input,offset,limit);
        var adjustmentRows=relations.adjustmentsForShipments(tenant,shipments);
        var lineIds=charges.stream().map(c->(UUID)c.get("charge_line_id")).distinct().toList();
        var reviews=new HashMap<UUID,Map<String,Object>>();
        for(var review:relations.duplicateReviews(tenant,lineIds))
            reviews.put((UUID)review.get("charge_line_id"),review);
        var byShipment=new HashMap<UUID,List<Map<String,Object>>>();
        for(var charge:charges)byShipment.computeIfAbsent((UUID)charge.get("shipment_id"),key->new ArrayList<>()).add(charge);
        var termsCache=runTerms.get();
        // Direct chunk callers do not retain state; executeRun owns its thread's cache.
        if(termsCache==null)termsCache=new HashMap<>();
        if(termsCache.isEmpty())for(var term:relations.ratingTariffs(tenant,input))
            termsCache.put((UUID)term.get("id"),ContractTerms.parse(parse(term.get("terms").toString())));
        var writer=new RateWriter();
        for(var row:rows)rateShipment(tenant,run,row,byShipment.getOrDefault((UUID)row.get("shipment_id"),List.of()),
            adjustmentRows,reviews,writer,termsCache);
        writer.flush(relations,tenant);
        if(offset==0)failpoint.halt("HALT_MID_CHUNK");
        return rows.size();
    }

    /** Collects one chunk's expected/assessment/finding rows so they are written in batches. */
    private static final class RateWriter{
        private final List<Object[]> expected=new ArrayList<>(),assessments=new ArrayList<>(),findings=new ArrayList<>();
        void flush(ParcelRelationRepository relations,TenantContext tenant){
            relations.batchExpected(tenant,expected);
            relations.batchAssessments(tenant,assessments);
            relations.batchFindings(tenant,findings);
        }
    }

    private void rateShipment(TenantContext tenant,UUID run,Map<String,Object> row,List<Map<String,Object>> charges,
            List<Map<String,Object>> adjustmentRows,Map<UUID,Map<String,Object>> reviews,RateWriter writer,
            Map<UUID,ContractTerms> termsCache){
        UUID revision=(UUID)row.get("revision_id");
        UUID tariff=(UUID)row.get("tariff_version_id");
        ContractTerms terms=tariff==null?null:termsCache.get(tariff);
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
            writer.expected.add(new Object[]{id,tenant.tenant(),run,revision,tariff,obligation.feeCode(),
                BigDecimal.valueOf(obligation.amountCents()).movePointLeft(2),write(obligation.formula())});
            expectedIds.put(obligation.feeCode(),id);
            expectedCents.put(obligation.feeCode(),obligation.amountCents());
        }
        var lineIds=new HashSet<UUID>();
        for(var charge:charges)lineIds.add((UUID)charge.get("charge_line_id"));
        UUID shipmentId=(UUID)row.get("shipment_id");
        var confirmedByLine=new HashMap<UUID,List<Map<String,Object>>>();
        var pendingByLine=new HashMap<UUID,List<Map<String,Object>>>();
        var bySourceLine=new HashMap<UUID,Map<String,Object>>();
        for(var link:adjustmentRows){
            UUID sourceLine=(UUID)link.get("source_line_id");
            UUID targetLine=(UUID)link.get("target_line_id");
            UUID proposedLine=(UUID)link.get("proposed_line_id");
            bySourceLine.put(sourceLine,link);
            if(!lineIds.contains(sourceLine)&&!lineIds.contains(targetLine)&&!lineIds.contains(proposedLine))continue;
            if("CONFIRMED".equals(link.get("state"))&&targetLine!=null)
                confirmedByLine.computeIfAbsent(targetLine,key->new ArrayList<>()).add(link);
            else if("PENDING".equals(link.get("state"))&&proposedLine!=null
                &&Objects.equals(link.get("source_shipment"),shipmentId))
                pendingByLine.computeIfAbsent(proposedLine,key->new ArrayList<>()).add(link);
        }
        var originals=charges.stream().filter(c->"ORIGINAL".equals(c.get("line_kind"))).toList();
        var byFee=new HashMap<String,List<Map<String,Object>>>();
        for(var charge:originals)byFee.computeIfAbsent(fee(charge),key->new ArrayList<>()).add(charge);
        var canonical=new HashMap<String,UUID>();
        for(var group:byFee.entrySet()){
            var sorted=group.getValue().stream().sorted(chargeOrder()).toList();
            canonical.put(group.getKey(),(UUID)sorted.getFirst().get("charge_line_id"));
        }
        for(var charge:charges){
            UUID chargeId=(UUID)charge.get("charge_revision_id");
            UUID lineId=(UUID)charge.get("charge_line_id");
            String kind=String.valueOf(charge.get("line_kind"));
            String code=fee(charge);
            BigDecimal amount=(BigDecimal)charge.get("original_amount");
            if(!"ORIGINAL".equals(kind)){
                var link=bySourceLine.get(lineId);
                String state=link==null?null:String.valueOf(link.get("state"));
                if(link==null){
                    record(writer,tenant,run,null,chargeId,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",amount,null,
                        "ADJUSTMENT_UNLINKED","补收/冲销行没有关联记录，需人工处理","NEEDS_EVIDENCE");
                }else if("CONFIRMED".equals(state)){
                    record(writer,tenant,run,null,chargeId,"RATED","VALID","UNMATCHED","INELIGIBLE",amount,null,
                        "ADJUSTMENT_APPLIED","已关联原收费 "+text(link,"target_statement")+"/"+text(link,"target_line")
                            +"，金额并入原行净计费","CONFIRMED");
                }else if("REJECTED".equals(state)){
                    record(writer,tenant,run,null,chargeId,"RATED","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",amount,null,
                        "ADJUSTMENT_REJECTED","已排除关联，需人工确认该收费依据","NEEDS_EVIDENCE");
                }else{
                    String target=link.get("proposed_statement")!=null
                        ?text(link,"proposed_statement")+"/"+text(link,"proposed_line")
                        :Objects.toString(link.get("reference_statement"),"")+"/"+Objects.toString(link.get("reference_line"),"");
                    record(writer,tenant,run,null,chargeId,"RATED","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",amount,null,
                        "ADJUSTMENT_PENDING","待关联原收费 "+target+"，确认前不计入净计费","NEEDS_EVIDENCE");
                }
                continue;
            }
            var confirmed=confirmedByLine.getOrDefault(lineId,List.of());
            int delta=confirmed.stream().mapToInt(link->cents((BigDecimal)link.get("source_amount"))).sum();
            BigDecimal net=amount.add(BigDecimal.valueOf(delta).movePointLeft(2));
            String breakdown=adjustmentBreakdown(amount,confirmed,net);
            boolean hasPending=!pendingByLine.getOrDefault(lineId,List.of()).isEmpty();
            if(!FEES.contains(code)){
                record(writer,tenant,run,expectedIds.get(code),chargeId,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
                    net,null,"UNKNOWN_FEE_CODE","费目 "+code+" 未在合同映射中定义，需人工分类","NEEDS_EVIDENCE");
                continue;
            }
            if(cancelled){
                int billed=cents(net);
                if(billed==0){
                    record(writer,tenant,run,null,chargeId,"RATED","VALID","MATCHED","INELIGIBLE",net,BigDecimal.ZERO.setScale(2),null,null,"CONFIRMED");
                }else{
                    record(writer,tenant,run,null,chargeId,"RATED","VALID","OVERBILLED","ELIGIBLE",net,
                        BigDecimal.valueOf(billed).movePointLeft(2),"CHARGE_ON_CANCELLED_LABEL",
                        "交运前已取消标签，账单仍收取 "+ParcelRating.yuan(billed)+" 元","CONFIRMED");
                }
                continue;
            }
            boolean duplicate=byFee.getOrDefault(code,List.of()).size()>1&&!lineId.equals(canonical.get(code));
            if(duplicate){
                var review=reviews.get(lineId);
                String state=review==null?null:String.valueOf(review.get("state"));
                var first=byFee.get(code).stream().sorted(chargeOrder()).findFirst().orElse(charge);
                String original=text(first,"statement_number")+"/"+text(first,"external_line_id");
                if("CONFIRMED".equals(state)){
                    int difference=cents(net);
                    BigDecimal value=BigDecimal.valueOf(difference).movePointLeft(2);
                    String conclusion=difference==0?"MATCHED":"OVERBILLED";
                    String eligibility=difference==0?"INELIGIBLE":"ELIGIBLE";
                    record(writer,tenant,run,null,chargeId,"RATED","VALID",conclusion,eligibility,net,value,
                        "DUPLICATE_CONFIRMED","已确认与账单 "+original+" 为同一收费的重复列支，不增加合同应收；本行 "
                            +ParcelRating.yuan(difference)+" 元可争议","CONFIRMED");
                }else if("REJECTED".equals(state)){
                    record(writer,tenant,run,null,chargeId,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",net,null,
                        "DUPLICATE_REJECTED","已排除重复，但合同未提供新增应收依据，转人工补证","NEEDS_EVIDENCE");
                }else{
                    record(writer,tenant,run,null,chargeId,"UNRATEABLE","NEEDS_EVIDENCE","SUSPECTED_DUPLICATE","NEEDS_REVIEW",net,null,
                        "DUPLICATE_SUSPECTED","与账单 "+original+" 同费目重复，确认或排除后再计算可争议金额","NEEDS_EVIDENCE");
                }
                continue;
            }
            if(hasPending){
                record(writer,tenant,run,expectedIds.get(code),chargeId,"RATED","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
                    net,null,"ADJUSTMENT_PENDING","该运单存在待关联的补收/冲销，净计费待确认","NEEDS_EVIDENCE");
                continue;
            }
            if(rating==null){
                record(writer,tenant,run,null,chargeId,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
                    net,null,"NO_CONTRACT_VERSION","交运日期没有唯一已发布合同版本，请补齐合同后再复算","NEEDS_EVIDENCE");
                continue;
            }
            if(code.equals("PEAK")&&ContractTerms.PEAK_BUNDLED.equals(terms.peakBillingMode())){
                record(writer,tenant,run,expectedIds.get("PEAK"),chargeId,"UNRATEABLE","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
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
                reason="计费 "+ParcelRating.yuan(billed)+" 元，合同应收 "+ParcelRating.yuan(expected)
                    +" 元，差额 "+ParcelRating.yuan(Math.abs(diff))+" 元";
            }
            if(code.equals("REMOTE")&&expected==0&&diff>0){
                finding="UNAUTHORIZED_SURCHARGE";
                reason="交运记录未确认偏远授权或合同未允许收取偏远费，账单列支 "+ParcelRating.yuan(billed)+" 元";
            }
            UUID assessment=record(writer,tenant,run,expectedIds.get(code),chargeId,"RATED","VALID",conclusion,eligibility,net,difference,
                finding,reason,"CONFIRMED");
            if(!confirmed.isEmpty())
                writer.findings.add(new Object[]{UUID.randomUUID(),tenant.tenant(),assessment,"ADJUSTMENT_APPLIED",
                    breakdown,"CONFIRMED"});
        }
        if(rating!=null&&!cancelled&&byFee.get("BASE")==null&&expectedIds.containsKey("BASE")){
            record(writer,tenant,run,expectedIds.get("BASE"),null,"RATED","NEEDS_EVIDENCE","UNMATCHED","NEEDS_REVIEW",
                null,null,"MISSING_BASE_CHARGE","已交运但账单缺少基础费，预期 "
                    +ParcelRating.yuan(expectedCents.get("BASE"))+" 元","NEEDS_EVIDENCE");
        }
    }

    private static String adjustmentBreakdown(BigDecimal amount,List<Map<String,Object>> links,BigDecimal net){
        if(links.isEmpty())return null;
        var text=new StringBuilder("原始收费 ").append(money(amount)).append(" 元");
        for(var link:links){
            BigDecimal value=(BigDecimal)link.get("source_amount");
            text.append(value.signum()<0?" 冲销 ":" 补收 ").append(money(value.abs())).append(" 元");
        }
        return text.append("，净计费 ").append(money(net)).append(" 元").toString();
    }

    private static String money(BigDecimal value){
        return value.setScale(2,RoundingMode.UNNECESSARY).toPlainString();
    }

    private static String fee(Map<String,Object> charge){
        return String.valueOf(charge.get("fee_code")).toUpperCase(Locale.ROOT);
    }

    private static String text(Map<String,Object> row,String key){
        return Objects.toString(row.get(key),"");
    }

    private static Comparator<Map<String,Object>> chargeOrder(){
        return Comparator.comparing((Map<String,Object> row)->text(row,"charge_created_at"))
            .thenComparing(row->text(row,"statement_number"))
            .thenComparing(row->text(row,"external_line_id"))
            .thenComparing(row->text(row,"charge_line_id"));
    }

    private UUID record(RateWriter writer,TenantContext tenant,UUID run,UUID expected,UUID charge,String calculation,
            String quality,String conclusion,String eligibility,BigDecimal net,BigDecimal difference,String code,
            String reason,String evidence){
        UUID assessment=UUID.randomUUID();
        writer.assessments.add(new Object[]{assessment,tenant.tenant(),run,expected,charge,calculation,quality,
            conclusion,eligibility,"CNY",net,difference});
        if(code!=null)writer.findings.add(new Object[]{UUID.randomUUID(),tenant.tenant(),assessment,code,reason,evidence});
        return assessment;
    }

    /* ---------- detail ---------- */

    public Map<String,Object> detail(UUID input,int offset,int limit){
        if(auditRemote()){
            if(offset<0||limit<1||limit>200)throw new IllegalArgumentException("分页范围无效");
            return auditReplies.object(audit.relationDetail(access.current(),input,offset,limit));
        }
        if(offset<0||limit<1||limit>200)throw new IllegalArgumentException("分页范围无效");
        var tenant=access.current();
        return relations.inRead(tenant,()->{
            var head=relations.input(tenant,input);
            UUID run=head.get("published_run_id")==null?null:(UUID)head.get("published_run_id");
            var totals=new LinkedHashMap<String,Object>();
            Map<String,Object> stored=null;
            if(run!=null){
                stored=relations.storedTotals(tenant,run);
                totals.putAll(stored!=null?stored:relations.totals(tenant,input,run));
            }
            List<String> contractIds=null;
            if(stored!=null&&stored.get("contracts") instanceof List<?> list)
                contractIds=list.stream().map(String::valueOf).toList();
            var contracts=new ArrayList<Map<String,Object>>();
            for(var row:relations.usedContracts(tenant,input,contractIds)){
                var version=new LinkedHashMap<String,Object>(row);
                version.put("start_date",((java.sql.Date)row.get("start_date")).toLocalDate().toString());
                version.put("end_date",((java.sql.Date)row.get("end_date")).toLocalDate().toString());
                contracts.add(version);
            }
            var rows=run==null?List.<Map<String,Object>>of():relations.shipmentPage(tenant,input,offset,limit);
            var revisions=rows.stream().map(row->(UUID)row.get("revision_id")).toList();
            var shipments=rows.stream().map(row->(UUID)row.get("shipment_id")).toList();
            var expected=relations.expectedFor(tenant,run,revisions);
            var charges=relations.obligationCharges(tenant,input,shipments);
            var adjustmentList=relations.adjustmentsForShipments(tenant,shipments);
            var reviews=relations.duplicateReviews(tenant,
                charges.stream().map(charge->(UUID)charge.get("charge_line_id")).distinct().toList());
            var reviewsByLine=new HashMap<UUID,Map<String,Object>>();
            for(var review:reviews)reviewsByLine.put((UUID)review.get("charge_line_id"),review);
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
            var termsByVersion=new HashMap<UUID,ContractTerms>();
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
                ContractTerms terms=null;
                if(row.get("tariff_version_id")!=null&&row.get("terms")!=null){
                    UUID version=(UUID)row.get("tariff_version_id");
                    terms=termsByVersion.get(version);
                    if(terms==null){
                        terms=ContractTerms.parse(parse(row.get("terms").toString()));
                        termsByVersion.put(version,terms);
                    }
                }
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
            var byShipmentFee=new LinkedHashMap<String,List<Map<String,Object>>>();
            for(var charge:charges)if("ORIGINAL".equals(charge.get("line_kind")))
                byShipmentFee.computeIfAbsent(charge.get("shipment_id")+"|"+fee(charge),key->new ArrayList<>()).add(charge);
            var duplicates=new ArrayList<Map<String,Object>>();
            for(var group:byShipmentFee.values()){
                if(group.size()<2)continue;
                var sorted=group.stream().sorted(chargeOrder()).toList();
                var first=sorted.getFirst();
                for(int index=1;index<sorted.size();index++){
                    var charge=sorted.get(index);
                    var item=new LinkedHashMap<String,Object>();
                    item.put("charge",charge);
                    item.put("canonical",first);
                    item.put("review",reviewsByLine.get((UUID)charge.get("charge_line_id")));
                    var found=assessmentsByCharge.get((UUID)charge.get("charge_revision_id"));
                    item.put("assessment",found==null||found.isEmpty()?null:found.getFirst());
                    duplicates.add(item);
                }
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
            var latest=new LinkedHashMap<String,Object>();
            latest.put("id",head.get("run_id"));latest.put("status",head.get("run_status"));
            latest.put("offset",head.get("run_offset"));latest.put("total",head.get("run_total"));
            latest.put("error",head.get("run_error"));latest.put("cancelRequested",head.get("run_cancel_requested"));
            latest.put("generation",head.get("run_generation"));latest.put("startedAt",head.get("run_started_at"));
            latest.put("finishedAt",head.get("run_finished_at"));latest.put("leaseOwner",head.get("run_lease_owner"));
            latest.put("leaseExpiresAt",head.get("run_lease_expires_at"));
            out.put("input",head);out.put("contracts",contracts);out.put("totals",totals);
            out.put("published",run!=null);out.put("run",latest);
            out.put("rows",outRows);out.put("unmatched",unmatched);
            out.put("adjustments",adjustmentList);out.put("duplicates",duplicates);
            out.put("offset",offset);out.put("limit",limit);
            out.put("total",totals.getOrDefault("shipments",0));
            return out;
        });
    }

    /* ---------- D03 confirmations and recalculation ---------- */

    public Map<String,Object> confirmAdjustment(UUID id,UUID targetRevision,String reason){
        if(auditRemote())return auditReplies.object(audit.confirmAdjustment(access.current(),id,targetRevision,reason));
        if(reason!=null&&reason.length()>500)throw new IllegalArgumentException("处理说明不能超过500字");
        var tenant=access.current();
        var confirmed=relations.inWrite(tenant,()->{
            var current=relations.adjustment(tenant,id);
            if("CONFIRMED".equals(current.get("state")))throw new IllegalArgumentException("该补收/冲销已确认关联，不能重复处理");
            if("REJECTED".equals(current.get("state")))throw new IllegalArgumentException("该补收/冲销已排除，不能再次确认");
            UUID sourceShipment=(UUID)current.get("source_shipment");
            if(sourceShipment==null)
                throw new IllegalArgumentException("调整来源行尚未关联仓库交运记录，请先导入包含该运单的仓库表");
            var target=resolveTarget(tenant,current,targetRevision);
            UUID targetLine=(UUID)target.get("charge_line_id");
            UUID targetShipment=(UUID)target.get("shipment_id");
            if(targetShipment==null)throw new IllegalArgumentException("原收费行尚未关联仓库交运记录，请先补齐仓库表");
            if(!targetShipment.equals(sourceShipment))throw new IllegalArgumentException("补收/冲销只能关联同一运单的原收费");
            if(!String.valueOf(target.get("currency")).equals(String.valueOf(current.get("currency"))))
                throw new IllegalArgumentException("补收/冲销与原收费币种不一致，不能关联");
            if(!"ORIGINAL".equals(target.get("line_kind")))throw new IllegalArgumentException("补收/冲销只能关联原始收费行，不能关联其他调整");
            relations.lockChargeLine(tenant,targetLine);
            var locked=relations.lockAdjustment(tenant,id);
            if(!"PENDING".equals(locked.get("state")))throw new IllegalArgumentException("该补收/冲销状态已变化，请刷新后重试");
            var latest=relations.revisionRow(tenant,targetLine);
            BigDecimal net=((BigDecimal)latest.get("original_amount"))
                .add(relations.confirmedNet(tenant,targetLine)).add((BigDecimal)current.get("source_amount"));
            if(net.signum()<0)throw new IllegalArgumentException("冲销金额超过原收费净额，不能形成负数净计费");
            int changed=relations.confirmAdjustment(tenant,id,(UUID)latest.get("id"),targetShipment,
                Objects.toString(reason,""),tenant.actor());
            if(changed!=1)throw new ConcurrentModificationException("该补收/冲销已被其他操作处理，请刷新");
            relations.event(tenant,"ADJUSTMENT_CONFIRMED",id.toString(),Map.of("target",latest.get("id").toString(),
                "shipment",targetShipment.toString(),"net",net.toPlainString()));
            return planChange(tenant,Map.of("id",id,"state","CONFIRMED","net",net),
                relations.inputsForShipment(tenant,List.of(sourceShipment)),"ADJUST_CONFIRM");
        });
        var runs=confirmed.runs();executeLegacy(tenant,runs);
        var out=new LinkedHashMap<>(confirmed.result());out.put("runs",runs);if(!runs.isEmpty())out.put("status","QUEUED");
        return out;
    }
    private record Change(Map<String,Object> result,List<UUID> runs) {}
    private Change planChange(TenantContext tenant,Map<String,Object> result,List<UUID> inputs,String kind){
        return new Change(result,prepareRuns(tenant,inputs,kind));
    }

    public Map<String,Object> rejectAdjustment(UUID id,String reason){
        if(auditRemote())return auditReplies.object(audit.rejectAdjustment(access.current(),id,reason));
        if(reason==null||reason.isBlank())throw new IllegalArgumentException("请填写排除理由");
        if(reason.length()>500)throw new IllegalArgumentException("处理说明不能超过500字");
        var tenant=access.current();
        var changed=relations.inWrite(tenant,()->{
            var current=relations.adjustment(tenant,id);
            if("REJECTED".equals(current.get("state")))return new Change(Map.of("id",id,"state","REJECTED"),List.of());
            if("CONFIRMED".equals(current.get("state")))throw new IllegalArgumentException("该调整已确认关联，不能排除");
            UUID shipment=(UUID)current.get("source_shipment");
            relations.lockAdjustment(tenant,id);
            int updated=relations.rejectAdjustment(tenant,id,reason,tenant.actor());
            if(updated!=1)throw new ConcurrentModificationException("该调整已被其他操作处理，请刷新");
            relations.event(tenant,"ADJUSTMENT_REJECTED",id.toString(),Map.of("reason",reason));
            return planChange(tenant,Map.of("id",id,"state","REJECTED"),
                shipment==null?List.<UUID>of():relations.inputsForShipment(tenant,List.of(shipment)),"ADJUST_REJECT");
        });
        var runs=changed.runs();executeLegacy(tenant,runs);
        var out=new LinkedHashMap<>(changed.result());out.put("runs",runs);if(!runs.isEmpty())out.put("status","QUEUED");
        return out;
    }

    public Map<String,Object> reviewDuplicate(UUID chargeRevisionId,String decision,UUID canonicalLineId,String reason){
        if(auditRemote())return auditReplies.object(audit.reviewDuplicate(access.current(),chargeRevisionId,decision,
            canonicalLineId,reason));
        if(!"CONFIRMED".equals(decision)&&!"REJECTED".equals(decision))
            throw new IllegalArgumentException("请选择确认重复或排除重复");
        if(reason==null||reason.isBlank())throw new IllegalArgumentException("请填写复核理由");
        if(reason.length()>500)throw new IllegalArgumentException("复核理由不能超过500字");
        var tenant=access.current();
        var changed=relations.inWrite(tenant,()->{
            var revision=relations.revision(tenant,chargeRevisionId);
            if(revision==null)throw new IllegalArgumentException("收费行不存在");
            if(!"ORIGINAL".equals(revision.get("line_kind")))throw new IllegalArgumentException("只有原始收费行需要重复复核");
            UUID shipment=(UUID)revision.get("shipment_id");
            if(shipment==null)throw new IllegalArgumentException("该收费行尚未关联仓库交运记录，请先补齐仓库表");
            UUID line=(UUID)revision.get("charge_line_id");
            var others=relations.duplicateCandidates(tenant,shipment,String.valueOf(revision.get("fee_code"))).stream()
                .filter(candidate->!line.equals(candidate.get("charge_line_id"))).toList();
            if(others.isEmpty())throw new IllegalArgumentException("该运单没有其他同费目收费，不能确认重复");
            UUID canonical=canonicalLineId==null?(UUID)others.getFirst().get("charge_line_id"):canonicalLineId;
            if(canonical.equals(line)||others.stream().noneMatch(candidate->canonical.equals(candidate.get("charge_line_id"))))
                throw new IllegalArgumentException("所选原收费不属于同一运单的同费目候选");
            relations.lockChargeLine(tenant,line);
            var existing=relations.duplicateReview(tenant,line);
            if(existing!=null){
                if(!String.valueOf(existing.get("state")).equals(decision)
                    ||!canonical.equals(existing.get("canonical_line_id")))
                    throw new ConcurrentModificationException("该收费行已复核，请刷新后查看结论");
                return new Change(Map.of("id",line,"state",decision),List.of());
            }
            int inserted=relations.insertDuplicateReview(tenant,line,canonical,decision,reason,tenant.actor());
            if(inserted!=1)throw new ConcurrentModificationException("该收费行已被其他操作复核，请刷新");
            relations.event(tenant,"CONFIRMED".equals(decision)?"DUPLICATE_CONFIRMED":"DUPLICATE_REJECTED",
                line.toString(),Map.of("canonical",canonical.toString(),"reason",reason));
            return planChange(tenant,Map.of("id",line,"state",decision),relations.inputsForShipment(tenant,List.of(shipment)),"DUPLICATE_REVIEW");
        });
        var runs=changed.runs();executeLegacy(tenant,runs);
        var out=new LinkedHashMap<>(changed.result());out.put("runs",runs);if(!runs.isEmpty())out.put("status","QUEUED");
        return out;
    }

    public Map<String,Object> recalculate(UUID input){
        if(auditRemote())return auditReplies.object(audit.relationRecalculate(access.current(),input));
        var tenant=access.current();
        var head=relations.inRead(tenant,()->relations.input(tenant,input));
        if(!"PUBLISHED".equals(head.get("status")))throw new IllegalArgumentException("只有已发布的输入才能重新复算");
        return Map.of("id",input,"runs",recalculate(tenant,List.of(input),"RECALCULATE"),"status","QUEUED");
    }

    private Map<String,Object> resolveTarget(TenantContext tenant,Map<String,Object> adjustment,UUID targetRevision){
        if(targetRevision!=null){
            var revision=relations.revision(tenant,targetRevision);
            if(revision==null)throw new IllegalArgumentException("所选原收费行不存在或已变更");
            return revision;
        }
        String carrier=Objects.toString(adjustment.get("carrier"),"");
        String statement=Objects.toString(adjustment.get("reference_statement"),
            Objects.toString(adjustment.get("source_statement"),""));
        String line=Objects.toString(adjustment.get("reference_line"),"");
        if(line.isBlank())throw new IllegalArgumentException("补收/冲销缺少原行号，无法关联");
        var resolved=relations.resolveOriginal(tenant,carrier,statement,line);
        if(resolved==null)throw new IllegalArgumentException("尚未找到账单 "+statement+"/"+line+" 的原始收费行，请先导入原票后再确认");
        return resolved;
    }

    private List<UUID> recalculate(TenantContext tenant,List<UUID> inputs,String kind){
        var runs=relations.inWrite(tenant,()->prepareRuns(tenant,inputs,kind));
        executeLegacy(tenant,runs);
        return runs;
    }
    private void executeLegacy(TenantContext tenant,List<UUID> runs){
        if(dispatch!=null)return;
        for(UUID run:runs){
            var row=relations.inRead(tenant,()->relations.run(tenant,run));
            executeRun(tenant,(UUID)row.get("input_revision_id"),run);
        }
    }
    private List<UUID> prepareRuns(TenantContext tenant,List<UUID> inputs,String kind){
        var runs=new ArrayList<UUID>();
        var ordered=inputs.stream().distinct().sorted().toList();
        for(UUID input:ordered)relations.lockInput(tenant,input);
        for(UUID input:ordered){
            var head=relations.inRead(tenant,()->relations.input(tenant,input));
            if(!"PUBLISHED".equals(head.get("status")))continue;
            UUID run=relations.inWrite(tenant,()->prepareRun(tenant,input,true,kind));
            relations.inWrite(tenant,()->{
                relations.event(tenant,"PARCEL_RELATION_RECALCULATE",input.toString(),Map.of("run",run.toString(),"trigger","D03"));
                return null;
            });
            runs.add(run);
        }
        return runs;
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
    /** Fixed identity of one run: file content, selected contract versions, rule and implementation. */
    static String inputDigest(String datasetSha,String carrier,String contract,List<Version> versions){
        var text=new StringBuilder("relations-run\n").append(datasetSha).append('\n').append(carrier).append('\n')
            .append(contract).append('\n').append(ParcelRelationRepository.RULE_VERSION).append('\n')
            .append(IMPLEMENTATION).append('\n');
        versions.stream().sorted(Comparator.comparing(version->version.id().toString())).forEach(version->
            text.append(version.id()).append(':').append(version.from()).append(':').append(version.through()).append('\n'));
        return HexFormat.of().formatHex(sha().digest(text.toString().getBytes(StandardCharsets.UTF_8)));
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
