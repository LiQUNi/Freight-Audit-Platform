package com.example.freightaudit.ingestion;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.ingestion.*;
import com.example.freightaudit.batch.AuditBatch;
import com.example.freightaudit.dispute.DisputeService;
import com.example.freightaudit.security.DemoQuota;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.launch.JobOperator;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.commons.csv.*;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.io.StringWriter;
import java.time.*;
import java.util.*;
import com.example.freightaudit.web.*;


@org.springframework.stereotype.Service

public class AuditApplicationService {
    private final AuditStore store;
    private final AuditBatch batch;
    private final JobOperator launcher;
    private final Job job;
    private final InvoiceExtractionService extraction;
    private final DisputeService disputes;
    private final ModelGateway model;
    private final PrivacyMasker masker;
    private final Clock clock;
    private final DemoQuota quota;
    private final boolean demoEnabled;
    private final SourceDocuments documents;
    private final com.example.freightaudit.security.TenantAccess tenantAccess;
    private final com.example.freightaudit.reconciliation.ReconciliationSchedulingState schedulingState;
    private final com.example.freightaudit.document.RemoteDocumentClient remote;
    private final com.example.freightaudit.document.RemoteReplies replies;
    private final boolean remoteEnabled;
    private final com.example.freightaudit.auditremote.AuditServiceClient audit;
    private final com.example.freightaudit.auditremote.AuditReplies auditReplies;
    private final com.example.freightaudit.dispute.DisputeRemote disputeRemote;
    public AuditApplicationService(AuditStore store,AuditBatch batch,JobOperator launcher,Job job,InvoiceExtractionService extraction,
            DisputeService disputes,ModelGateway model,PrivacyMasker masker,Clock clock,DemoQuota quota,@Value("${audit.demo.enabled}") boolean demoEnabled,
            SourceDocuments documents,com.example.freightaudit.security.TenantAccess tenantAccess,
            com.example.freightaudit.reconciliation.ReconciliationSchedulingState schedulingState,
            com.example.freightaudit.document.RemoteDocumentClient remote,
            com.example.freightaudit.document.RemoteReplies replies,
            com.example.freightaudit.auditremote.AuditServiceClient audit,
            com.example.freightaudit.auditremote.AuditReplies auditReplies,
            com.example.freightaudit.dispute.DisputeRemote disputeRemote,
            @Value("${audit.document.remote-enabled:false}") boolean remoteEnabled,
            @Value("${audit.remote.enabled:false}") boolean auditRemoteEnabled) {
        this.store=store;this.batch=batch;this.launcher=launcher;this.job=job;this.extraction=extraction;this.disputes=disputes;
        this.model=model;this.masker=masker;this.clock=clock;this.quota=quota;this.demoEnabled=demoEnabled;
        this.documents=documents;this.tenantAccess=tenantAccess;this.schedulingState=schedulingState;
        this.remote=remote;this.replies=replies;this.remoteEnabled=remoteEnabled;
        this.audit=auditRemoteEnabled?audit:null;this.auditReplies=auditReplies;this.disputeRemote=disputeRemote;
    }
    private boolean disputeRemote(){return disputeRemote!=null&&disputeRemote.enabled();}
    private boolean auditRemote(){return audit!=null&&audit.enabled();}
    /** 数据集导入：远程模式只把载荷交给 audit，宿主不再写 dataset/audit_run。 */
    private UUID importDataset(String payload,String actor){
        if(auditRemote()){
            var body=auditReplies.object(audit.importDataset(tenantAccess.current(),payload));
            return UUID.fromString(String.valueOf(body.get("dataset")));
        }
        return store.importDataset(payload,actor);
    }
    private com.fasterxml.jackson.databind.node.ObjectNode dataset(UUID id){
        if(auditRemote())return MAPPER.valueToTree(auditReplies.object(audit.dataset(tenantAccess.current(),id)));
        return object(store.dataset(id));
    }
    private List<?> datasetList(){
        if(auditRemote())return auditReplies.list(audit.datasets(tenantAccess.current()));
        return store.datasets();
    }
    
    public String login() {return "login";}
    private boolean databaseReachable(){
        try{
            var source=store.jdbc().getDataSource();
            if(source instanceof com.example.freightaudit.security.TenantDataSource tenantSource){
                try(var connection=tenantSource.rawConnection();var statement=connection.createStatement()){
                    statement.setQueryTimeout(2);
                    try(var rows=statement.executeQuery("select 1")){return rows.next()&&rows.getInt(1)==1;}
                }
            }
            return Integer.valueOf(1).equals(new org.springframework.jdbc.core.JdbcTemplate(source).queryForObject("select 1",Integer.class));
        }catch(Exception unavailable){return false;}
    }
     
    public Map<String,Object> health() {
        boolean database;
        var probe=java.util.concurrent.CompletableFuture.supplyAsync(this::databaseReachable);
        try{database=Boolean.TRUE.equals(probe.get(3,java.util.concurrent.TimeUnit.SECONDS));}
        catch(Exception timeout){probe.cancel(true);database=false;}
        var scheduling=schedulingState.snapshot();
        boolean degraded=database&&Boolean.TRUE.equals(scheduling.get("degraded"));
        var out=new LinkedHashMap<String,Object>();
        out.put("status",database?"healthy":"unhealthy");
        out.put("service","Java Freight Audit");
        out.put("model_available",model.available());
        out.put("ner_available",masker.ready());
        out.put("database",database?"up":"down");
        out.put("scheduling",!database?"unknown":degraded?"degraded":"ready");
        out.put("scheduling_reason",database?String.valueOf(scheduling.getOrDefault("reason","")):"DATABASE_UNAVAILABLE");
        out.put("role",scheduling.get("role"));
        out.put("mode",scheduling.get("mode"));
        out.put("quota",quota.healthStatus());
        out.put("quota_mode",quota.mode());
        return out;
    }
    
    public String detail( UUID run, String tracking,Model view,HttpServletRequest request) {
        Map<String,Object> caseRecord=disputeRemote()?disputeRemote.caseRecord(run,tracking):localCase(run,tracking);
        boolean prior;
        if(auditRemote()){
            var result=MAPPER.valueToTree(auditReplies.object(audit.result(tenantAccess.current(),run,tracking)));
            prior=disputeRemote()?disputeRemote.prior(run,tracking):Boolean.TRUE.equals(store.jdbc().queryForObject("""
                select exists(select 1 from claim_registration k where k.space=? and k.fingerprint=claim_key(?::jsonb))
                """,Boolean.class,store.space(),write(result)));
            return render(run,tracking,result,view,request,caseRecord,prior);
        }
        requirePublished(run);
        var result=store.result(run,tracking);
        prior=disputeRemote()?disputeRemote.prior(run,tracking):Boolean.TRUE.equals(store.jdbc().queryForObject("""
            select exists(select 1 from shipment_result s join claim_registration k on k.fingerprint=claim_key(s.body)
            where k.space=? and s.run_id=? and s.tracking_id=?)
            """,Boolean.class,store.space(),run,tracking));
        return render(run,tracking,result,view,request,caseRecord,prior);
    }
    /** 案件事实只在 dispute：远程可用时不再读宿主案件表；远程不可达时由调用方得到 503，不返回陈旧/空案件。 */
    private Map<String,Object> localCase(UUID run,String tracking){
        var cases=store.jdbc().queryForList("select * from dispute_case where space=? and run_id=? and tracking_id=?",
            store.space(),run,tracking);
        return cases.isEmpty()?null:cases.getFirst();
    }
    private String render(UUID run,String tracking,JsonNode result,Model view,HttpServletRequest request,
            Map<String,Object> caseRecord,boolean prior){
        view.addAttribute("result",result);view.addAttribute("runId",run);view.addAttribute("evidence",write(result.path("evidence")));
        view.addAttribute("caseRecord",caseRecord);view.addAttribute("modelAvailable",model.available());
        view.addAttribute("prior",prior);
        view.addAttribute("canReturn",request.isUserInRole("REVIEWER")||request.isUserInRole("ADMIN"));
        view.addAttribute("canSubmit",!request.isUserInRole("LOGISTICS"));
        view.addAttribute("canReview",!request.isUserInRole("VIEWER")&&!prior&&result.path("qualityIssues").isEmpty()&&n(result,"recoverable").signum()>0);
        view.addAttribute("readOnly",request.isUserInRole("VIEWER")||prior);
        var ev=result.path("evidence");
        view.addAttribute("basis",s(result,"currency").equals("USD")?
            "合同 "+s(ev,"contractId")+" · 分区 "+s(ev,"zone")+" · 计费 "+s(ev,"ratingWeight")+" 磅 · 基础费 "+s(ev,"baseRate")+" · 燃油费 "+s(ev,"fuel"):
            ev.has("ratingWeightGrams")?"费率版本 "+s(ev.path("rateRecord"),"rateId")+" · 实重 "+s(ev.path("warehouseRecord"),"scaleGrams")+" 克 · 计费 "+s(ev,"ratingWeightGrams")+" 克 · "+(ev.has("formula")?s(ev,"formula"):"请查看原费率记录"):"缺少仓库记录，请补充运单");
        long days=0;
        if(!s(result,"scanDate").isBlank()) days=30-java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(s(result,"scanDate")),LocalDate.now(clock));
        view.addAttribute("daysRemaining",days);return "detail";
    }
     @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    public String importFile( MultipartFile file,Principal user) throws Exception {
        if(file.isEmpty()||file.getSize()>2*1024*1024) throw new IllegalArgumentException("数据文件需在2MB以内");
        return "redirect:/tasks?dataset="+importDataset(new String(file.getBytes(),StandardCharsets.UTF_8),user.getName());
    }
     @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    public String sample( String kind,Principal user) throws Exception {
        String path=switch(kind) {case "UPS"->"fixtures/upstream/dataset.json";case "PARCEL"->"fixtures/parcel/dataset.json";default->throw new IllegalArgumentException("未知样例");};
        UUID data=importDataset(Files.readString(Path.of(path)),user.getName());return "redirect:/tasks?dataset="+data;
    }
     @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    public String run( UUID datasetId,Principal user) throws Exception {
        if(auditRemote()){
            var reply=auditReplies.object(audit.startDatasetRun(tenantAccess.current(),datasetId));
            return "redirect:/tasks?run="+reply.get("id");
        }
        UUID id=batch.enqueue(datasetId,launcher,job,user.getName());return "redirect:/tasks?run="+id;
    }
     @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    public String restart( UUID id,Principal user) throws Exception {
        if(auditRemote()){
            auditReplies.object(audit.restartDatasetRun(tenantAccess.current(),id));
            return "redirect:/tasks?run="+id;
        }
        store.requireRun(id);
        var row=store.jdbc().queryForMap("update audit_run set status='STARTING' where id=? and status='FAILED' returning dataset_id",id);
        batch.dispatch(id,(UUID)row.get("dataset_id"),launcher,job,user.getName());return "redirect:/tasks?run="+id;
    }
     
    public List<?> results( UUID run) {if(auditRemote())return auditReplies.list(audit.results(tenantAccess.current(),run));requirePublished(run);return store.results(run).stream().map(r->MAPPER.convertValue(r,Map.class)).toList();}
     
    public Map<String,Object> resultsPage( UUID run, int offset,
             int limit, String q) {
        if(auditRemote()){
            if(offset<0||limit<1||limit>200||q.length()>120)throw new IllegalArgumentException("分页范围无效");
            return auditReplies.object(audit.resultsPage(tenantAccess.current(),run,offset,limit,q));
        }
        requirePublished(run);
        if(offset<0||limit<1||limit>200||q.length()>120)throw new IllegalArgumentException("分页范围无效");
        String match=q.isEmpty()?"":" and position(? in tracking_id)>0";
        var args=new ArrayList<Object>();args.add(run);if(!q.isEmpty())args.add(q);args.add(limit);args.add(offset);args.add(run);
        var rows=store.jdbc().query("with page as materialized (select tracking_id from shipment_result where run_id=?"+match+
            " order by tracking_id limit ? offset ?) select s.queue_body::text from page p cross join lateral (select queue_body from shipment_result where run_id=? and tracking_id=p.tracking_id limit 1) s order by p.tracking_id",
            (rs,index)->MAPPER.convertValue(parse(rs.getString(1)),Map.class),args.toArray());
        Long count=q.isEmpty()?store.jdbc().queryForObject("select completed_count from audit_run where id=?",Long.class,run):
            store.jdbc().queryForObject("select count(*) from shipment_result where run_id=? and position(? in tracking_id)>0",Long.class,run,q);
        return Map.of("rows",rows,"total",count,"offset",offset,"limit",limit);
    }
      public List<?> runs() {return auditRemote()?auditReplies.list(audit.runs(tenantAccess.current())):store.runs();}
      public List<?> datasets() {return datasetList();}
     
    public Map<String,String> session(org.springframework.security.web.csrf.CsrfToken token,Principal user) {
        return Map.of("username",user.getName(),"csrfToken",token.getToken(),"csrfHeader",token.getHeaderName());
    }
      @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    public Map<String,Object> compatibleDispute( Map<String,Object> payload,HttpServletRequest http) {
        if(demoEnabled||store.space().startsWith("org:")||http.isUserInRole("OWNER")) quota.acquire(http.getSession().getId(),http.getRemoteAddr());
        return disputes.generateCompatible(payload);
    }
     @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS')")
    public String csv( UUID datasetId, String table, MultipartFile file,Principal actor) throws Exception {
        Set<String> sources=Set.of("raw_wms_package_scans","raw_edi_ups_invoices","raw_portal_extracted_invoices","raw_carrier_accessorial_charges");
        Set<String> contracts=Set.of("carrier_contract_terms","carrier_zone_matrix","carrier_service_levels","carrier_rate_card","carrier_fuel_surcharge_index","carrier_accessorial_tariff");
        if(!sources.contains(table)&&!contracts.contains(table)) throw new IllegalArgumentException("未知来源表");
        if(file.getSize()>2*1024*1024||file.isEmpty()) throw new IllegalArgumentException("CSV文件需在2MB以内");
        var dataset=dataset(datasetId);
        if(!s(dataset,"kind").equals("UPS")) throw new IllegalArgumentException("CSV按原版UPS表结构导入");
        var records=MAPPER.createArrayNode();
        try(var reader=new java.io.InputStreamReader(file.getInputStream(),StandardCharsets.UTF_8);
            var parser=CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get().parse(reader)) {
            for(var record:parser) records.add(object(record.toMap()));
        }
        if(records.isEmpty()) throw new IllegalArgumentException("CSV没有数据行");
        ((com.fasterxml.jackson.databind.node.ObjectNode)dataset.path(sources.contains(table)?"tables":"seeds")).set(table,records);
        dataset.put("name",s(dataset,"name")+" / "+table);
        return "redirect:/tasks?dataset="+importDataset(write(dataset),actor.getName());
    }
    public static String safe(String text) {return !text.isEmpty()&&"=+@-\t\r\n".indexOf(text.charAt(0))>=0?"'"+text:text;}
      @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    public Map<String,Object> extract( Map<String,String> request,Principal actor,HttpServletRequest http) {
        String raw=Objects.toString(request.get("raw_text"),"");
        if(raw.isBlank()||raw.length()>6000)throw new IllegalArgumentException("文本长度需为1到6000字符");
        if(demoEnabled||store.space().startsWith("org:")||http.isUserInRole("OWNER")) quota.acquire(http.getSession().getId(),http.getRemoteAddr());
        if(remoteEnabled)return replies.object(remote.extractBillText(tenantAccess.current(),raw));
        return extraction.extract(raw,raw.getBytes(StandardCharsets.UTF_8),"pasted.txt",actor.getName());
    }
     @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    public String extractForm( String text, MultipartFile file,Principal actor,Model view,HttpServletRequest http) throws Exception {
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);String filename="pasted.txt";
        if(file!=null&&!file.isEmpty()) {
            bytes=file.getBytes();filename=Objects.toString(file.getOriginalFilename(),"invoice.pdf");
            if(filename.toLowerCase(Locale.ROOT).endsWith(".txt")) text=new String(bytes,StandardCharsets.UTF_8);
            else {
                if(bytes.length>2*1024*1024||bytes.length<5||!new String(bytes,0,5,StandardCharsets.US_ASCII).equals("%PDF-")) throw new IllegalArgumentException("仅支持2MB以内文本PDF");
                if(remoteEnabled){
                    // 远程模式：受限解析与模型归 document；额度仍在宿主按用户动作扣减一次。
                    if(demoEnabled||store.space().startsWith("org:")||http.isUserInRole("OWNER")) quota.acquire(http.getSession().getId(),http.getRemoteAddr());
                    var remoteResult=replies.object(remote.extractBillFile(tenantAccess.current(),filename,bytes));
                    view.addAttribute("output",write(remoteResult));view.addAttribute("extractionId",remoteResult.get("extraction_id"));
                    view.addAttribute("datasets",datasetList());return "extraction";
                }
                try(var document=Loader.loadPDF(bytes)) {text=new PDFTextStripper().getText(document);}
                catch(java.io.IOException invalid){throw new IllegalArgumentException("无法读取 PDF，请检查文件是否损坏或加密");}
                if(text.isBlank())throw new IllegalArgumentException("没有可读取的文字，请上传文本 PDF 或粘贴账单");
            }
        }
        if(text.isBlank()||text.length()>6000)throw new IllegalArgumentException("文本长度需为1到6000字符");
        if(demoEnabled||store.space().startsWith("org:")||http.isUserInRole("OWNER")) quota.acquire(http.getSession().getId(),http.getRemoteAddr());
        if(remoteEnabled){
            var remoteResult=replies.object(remote.extractBillText(tenantAccess.current(),text));
            view.addAttribute("output",write(remoteResult));view.addAttribute("extractionId",remoteResult.get("extraction_id"));
            view.addAttribute("datasets",datasetList());return "extraction";
        }
        var result=extraction.extract(text,bytes,filename,actor.getName());
        view.addAttribute("output",write(result));view.addAttribute("extractionId",result.get("extraction_id"));view.addAttribute("datasets",datasetList());return "extraction";
    }
     @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    public String ingest( UUID id, UUID datasetId, String corrected,Principal user) {
        if(remoteEnabled){
            var saved=replies.object(remote.extraction(tenantAccess.current(),id));
            return "redirect:/tasks?dataset="+extraction.ingestRemote(id,datasetId,corrected,user.getName(),
                Objects.toString(saved.get("raw_text"),""),Objects.toString(saved.get("body"),"{}"));
        }
        return "redirect:/tasks?dataset="+extraction.ingest(id,datasetId,corrected,user.getName());
    }
     @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    public ResponseEntity<byte[]> source( UUID id) {
        if(remoteEnabled)return replies.bytes(remote.extractionOriginal(tenantAccess.current(),id));
        var tenant=tenantAccess.current();
        byte[] bytes=documents.legacyBytes(tenant,documents.forExtraction(tenant,id));
        String suffix=bytes.length>=5&&new String(bytes,0,5,StandardCharsets.US_ASCII).equals("%PDF-")?".pdf":".txt";
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header("Content-Disposition",ContentDisposition.attachment().filename("source-"+id+suffix).build().toString())
            .header("X-Content-Type-Options","nosniff").cacheControl(CacheControl.noStore()).body(bytes);
    }
     @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    public String savedExtraction( UUID id,Model view) {
        if(remoteEnabled){
            var saved=replies.object(remote.extraction(tenantAccess.current(),id));
            view.addAttribute("output",Objects.toString(saved.get("body"),
                Objects.toString(saved.get("status"),"")+" / "+Objects.toString(saved.get("error"),"")));
            view.addAttribute("extractionId",id);view.addAttribute("datasets",datasetList());return "extraction";
        }
        var saved=store.jdbc().queryForMap("select body::text,status,error from extraction where id=? and space=?",id,store.space());
        view.addAttribute("output",Objects.toString(saved.get("body"),saved.get("status")+" / "+saved.get("error")));
        view.addAttribute("extractionId",id);view.addAttribute("datasets",store.datasets());return "extraction";
    }
     @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    public String open( UUID run, String tracking,Principal actor) {
        disputes.open(run,tracking,actor.getName());return "redirect:/shipments/"+run+"/"+tracking;
    }
     @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    public String edit( UUID id, long version, String draft,Principal actor) {
        disputes.edit(id,version,draft,actor.getName());return caseRedirect(id);
    }
     @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER','LOGISTICS')")
    public String generate( UUID id,Principal actor,HttpServletRequest http) {
        if(demoEnabled||store.space().startsWith("org:")||http.isUserInRole("OWNER")) quota.acquire(http.getSession().getId(),http.getRemoteAddr());
        disputes.generate(id,actor.getName());return caseRedirect(id);
    }
     @PreAuthorize("hasAnyRole('ADMIN','REVIEWER','OWNER')")
    public String submit( UUID id, long version,Principal actor) {
        disputes.submit(id,version,actor.getName());return caseRedirect(id);
    }
     @PreAuthorize("hasAnyRole('ADMIN','OWNER','LOGISTICS','REVIEWER')")
    public ResponseEntity<String> download( UUID id) {
        String draft;
        if(disputeRemote()){
            draft=Objects.toString(disputeRemote.letterData(id).get("draft"),"");
        }else{
            store.requireCase(id);
            draft=Objects.toString(store.jdbc().queryForObject("select draft from dispute_case where id=?",String.class,id),"");
        }
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=dispute.txt").contentType(new MediaType("text","plain",StandardCharsets.UTF_8)).body(draft);
    }
    private String caseRedirect(UUID id) {
        Map<String,Object> row=disputeRemote()?disputeRemote.letterData(id)
            :store.jdbc().queryForMap("select run_id,tracking_id from dispute_case where id=?",id);
        return "redirect:/shipments/"+row.get("run_id")+"/"+row.get("tracking_id");
    }
    private boolean isPublished(UUID run) {
        store.requireRun(run);
        return "COMPLETED".equals(store.jdbc().queryForObject("select status from audit_run where id=?",String.class,run));
    }
    private void requirePublished(UUID run) {
        if(!isPublished(run)) throw new IllegalStateException("批次尚未成功发布，请查看任务状态或最后成功批次");
    }
}
