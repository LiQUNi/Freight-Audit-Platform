package com.example.freightaudit.audit.web;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.batch.AuditBatch;
import com.example.freightaudit.audit.ingestion.AuditStore;
import com.example.freightaudit.audit.ingestion.BillCandidateImportService;
import com.example.freightaudit.audit.ingestion.BillStatementImportService;
import com.example.freightaudit.audit.ingestion.ParcelRelationImportService;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.EnvelopeVerifier;
import com.example.freightaudit.audit.security.TenantContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * V3-04-D：run 提交/执行/取消/恢复、调整确认/排除、重复复核与账单确认的内部入口。
 * 全部走签名信封 + identity 动作复核；multipart 的摘要覆盖字段与各件内容哈希。
 */
@RestController
public class InternalAuditRunController {
    private final InternalAuditGuard guard;
    private final ParcelRelationImportService importer;
    private final BillStatementImportService statements;
    private final BillCandidateImportService candidates;
    private final AuditBatch batch;
    private final AuditStore store;
    private final JobOperator launcher;
    private final Job job;
    public InternalAuditRunController(InternalAuditGuard guard,ParcelRelationImportService importer,
            BillStatementImportService statements,BillCandidateImportService candidates,AuditBatch batch,
            AuditStore store,JobOperator launcher,Job job){
        this.guard=guard;this.importer=importer;this.statements=statements;this.candidates=candidates;
        this.batch=batch;this.store=store;this.launcher=launcher;this.job=job;
    }

    /* ---------- 关系导入（预览/确认） ---------- */

    @PostMapping("/internal/audit/relations/preview")
    public Object preview(@RequestParam("carrier") String carrier,@RequestParam("contract") String contract,
            @RequestParam("warehouse") MultipartFile warehouse,@RequestParam("bills") MultipartFile bills,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyDigest(envelope,signature,"RELATIONS_PREVIEW",
            canonical("RELATIONS_PREVIEW",carrier,contract,sha(warehouse),sha(bills)),"AUDIT_READ");
        return guard.scoped(tenant,()->importer.preview(carrier,contract,warehouse,bills));
    }

    @PostMapping("/internal/audit/relations/confirm")
    public Object confirm(@RequestParam("name") String name,@RequestParam("carrier") String carrier,
            @RequestParam("contract") String contract,
            @RequestParam("warehouse") MultipartFile warehouse,@RequestParam("bills") MultipartFile bills,
            @RequestParam("confirmation") String confirmation,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyDigest(envelope,signature,"RELATIONS_CONFIRM",
            canonical("RELATIONS_CONFIRM",name,carrier,contract,sha(warehouse),sha(bills),confirmation),
            "RECONCILIATION_SUBMIT");
        return guard.scoped(tenant,()->importer.confirm(name,carrier,contract,warehouse,bills,confirmation));
    }

    @GetMapping("/internal/audit/relations/{id}/detail")
    public Object detail(@PathVariable String id,@RequestParam(defaultValue="0") int offset,
            @RequestParam(defaultValue="50") int limit,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/relations/"+id+"/detail";
        var tenant=guard.verifyGet(envelope,signature,"RELATIONS_DETAIL",path,"AUDIT_READ");
        UUID input=uuid(id);
        return guard.scoped(tenant,()->importer.detail(input,offset,limit));
    }

    /* ---------- run 生命周期 ---------- */

    @GetMapping("/internal/audit/runs/{id}/status")
    public Object status(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/runs/"+id+"/status";
        var tenant=guard.verifyGet(envelope,signature,"RUN_STATUS",path,"AUDIT_READ");
        UUID run=uuid(id);
        return guard.scoped(tenant,()->importer.runStatus(run));
    }

    @PostMapping("/internal/audit/runs/{id}/resume")
    public Object resume(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"RUN_RESUME",body,"RECONCILIATION_SUBMIT");
        UUID run=uuid(id);
        return guard.scoped(tenant,()->importer.resume(run));
    }

    @PostMapping("/internal/audit/runs/{id}/cancel")
    public Object cancel(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"RUN_CANCEL",body,"RECONCILIATION_SUBMIT");
        UUID run=uuid(id);
        return guard.scoped(tenant,()->importer.cancel(run));
    }

    @PostMapping("/internal/audit/relations/{id}/recalculate")
    public Object recalculate(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"RELATIONS_RECALCULATE",body,"RECONCILIATION_SUBMIT");
        UUID input=uuid(id);
        return guard.scoped(tenant,()->importer.recalculate(input));
    }

    /* ---------- 调整/重复复核 ---------- */

    @PostMapping("/internal/audit/adjustments/{id}/confirm")
    public Object confirmAdjustment(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"ADJUSTMENT_CONFIRM",body,"RECONCILIATION_SUBMIT");
        var node=body==null||body.isBlank()?Json.MAPPER.createObjectNode():Json.parse(body);
        String target=Json.s(node,"targetRevision"),reason=Json.s(node,"reason");
        UUID adjustment=uuid(id),targetRevision=target.isBlank()?null:uuid(target);
        return guard.scoped(tenant,()->importer.confirmAdjustment(adjustment,targetRevision,reason));
    }

    @PostMapping("/internal/audit/adjustments/{id}/reject")
    public Object rejectAdjustment(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"ADJUSTMENT_REJECT",body,"RECONCILIATION_SUBMIT");
        var node=body==null||body.isBlank()?Json.MAPPER.createObjectNode():Json.parse(body);
        String reason=Json.s(node,"reason");
        UUID adjustment=uuid(id);
        return guard.scoped(tenant,()->importer.rejectAdjustment(adjustment,reason));
    }

    @PostMapping("/internal/audit/duplicates/{id}/review")
    public Object reviewDuplicate(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DUPLICATE_REVIEW_DECIDE",body,"DUPLICATE_REVIEW");
        var node=body==null||body.isBlank()?Json.MAPPER.createObjectNode():Json.parse(body);
        String decision=Json.s(node,"decision"),canonical=Json.s(node,"canonicalLineId"),reason=Json.s(node,"reason");
        UUID revision=uuid(id),canonicalLine=canonical.isBlank()?null:uuid(canonical);
        return guard.scoped(tenant,()->importer.reviewDuplicate(revision,decision,canonicalLine,reason));
    }

    /* ---------- 账单表与账单确认 ---------- */

    @PostMapping("/internal/audit/bills/statements")
    public Object uploadStatement(@RequestParam("carrier") String carrier,@RequestParam("contract") String contract,
            @RequestParam("file") MultipartFile file,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyDigest(envelope,signature,"BILL_STATEMENT_UPLOAD",
            canonical("BILL_STATEMENT_UPLOAD",carrier,contract,sha(file)),"CANDIDATE_REVIEW");
        return guard.scoped(tenant,()->statements.upload(carrier,contract,file));
    }

    @PostMapping("/internal/audit/bills/{id}/confirm")
    public Object confirmBill(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"BILL_CONFIRM_DECIDE",body,"BILL_CONFIRM");
        UUID bill=uuid(id);
        return guard.scoped(tenant,()->candidates.confirm(bill));
    }

    /* ---------- 旧数据集 run（Spring Batch 兼容路径） ---------- */

    @PostMapping("/internal/audit/dataset-runs")
    public Object startDatasetRun(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DATASET_RUN",body,"RECONCILIATION_SUBMIT");
        var node=body==null||body.isBlank()?Json.MAPPER.createObjectNode():Json.parse(body);
        UUID dataset=uuid(Json.s(node,"datasetId"));
        return guard.scoped(tenant,()->{
            store.dataset(dataset);
            UUID run=batch.enqueue(dataset,launcher,job,tenant.actor());
            return new LinkedHashMap<>(Map.of("id",run,"datasetId",dataset,"status","STARTING"));
        });
    }

    @PostMapping("/internal/audit/dataset-runs/{id}/restart")
    public Object restartDatasetRun(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"DATASET_RUN_RESTART",body,"RECONCILIATION_SUBMIT");
        UUID run=uuid(id);
        return guard.scoped(tenant,()->{
            store.requireRun(run);
            var row=store.jdbc().queryForMap(
                "update audit_run set status='STARTING' where id=? and status='FAILED' returning dataset_id",run);
            batch.dispatch(run,(UUID)row.get("dataset_id"),launcher,job,tenant.actor());
            return Map.of("id",run,"status","STARTING");
        });
    }

    /* ---------- helpers ---------- */

    private static String canonical(String... parts){
        var text=new StringBuilder();
        for(var part:parts)text.append(part==null?"":part).append('\n');
        return text.toString();
    }
    private static String sha(MultipartFile file){
        if(file==null)return "";
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.getBytes()));}
        catch(Exception failure){throw new IllegalArgumentException("无法读取上传文件");}
    }
    private static UUID uuid(String value){
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw AuditApiException.validation("标识无效");}
    }
}
