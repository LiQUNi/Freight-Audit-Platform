package com.example.freightaudit.audit.web;

import com.example.freightaudit.audit.Json;
import com.example.freightaudit.audit.ingestion.AuditStore;
import com.example.freightaudit.audit.ingestion.QueueRepository;
import com.example.freightaudit.audit.reconciliation.BillCandidateRepository;
import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.EnvelopeVerifier;
import com.example.freightaudit.audit.security.TenantContext;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 数据集/输入、run 结果、队列与账单复核的内部只读/复核接口。 */
@RestController
public class InternalAuditQueryController {
    private final InternalAuditGuard guard;
    private final AuditStore store;
    private final QueueRepository queue;
    private final BillCandidateRepository bills;
    public InternalAuditQueryController(InternalAuditGuard guard,AuditStore store,QueueRepository queue,
            BillCandidateRepository bills){
        this.guard=guard;this.store=store;this.queue=queue;this.bills=bills;
    }

    @GetMapping("/internal/audit/datasets")
    public Object datasets(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_DATASET_LIST","/internal/audit/datasets","AUDIT_READ");
        return guard.scoped(tenant,store::datasets);
    }

    @PostMapping("/internal/audit/datasets")
    public Object importDataset(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_DATASET_IMPORT",body,"RECONCILIATION_SUBMIT");
        if(body==null||body.isBlank())throw AuditApiException.validation("缺少数据集内容");
        return guard.scoped(tenant,()->Map.of("dataset",store.importDataset(body,tenant.actor())));
    }

    @GetMapping("/internal/audit/datasets/{id}")
    public Object dataset(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/datasets/"+id;
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_DATASET_VIEW",path,"AUDIT_READ");
        UUID dataset=uuid(id);
        return guard.scoped(tenant,()->store.dataset(dataset));
    }

    @GetMapping("/internal/audit/runs")
    public Object runs(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_RUN_LIST","/internal/audit/runs","AUDIT_READ");
        return guard.scoped(tenant,store::runs);
    }

    @GetMapping("/internal/audit/runs/{id}/results")
    public Object results(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/runs/"+id+"/results";
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_RESULT_LIST",path,"AUDIT_READ");
        UUID run=uuid(id);
        return guard.scoped(tenant,()->{
            store.requireRun(run);
            requirePublished(run);
            return store.results(run).stream().map(node->Json.MAPPER.convertValue(node,Map.class)).toList();
        });
    }

    @GetMapping("/internal/audit/runs/{id}/results/{tracking}")
    public Object result(@PathVariable String id,@PathVariable String tracking,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/runs/"+id+"/results/"+tracking;
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_RESULT_VIEW",path,"AUDIT_READ");
        UUID run=uuid(id);
        if(tracking.length()>120)throw AuditApiException.validation("运单号过长");
        return guard.scoped(tenant,()->{
            store.requireRun(run);
            requirePublished(run);
            return Json.MAPPER.convertValue(store.result(run,tracking),Map.class);
        });
    }

    /** 队列页/统计/导出共用同一筛选集合；案件状态由宿主组合，不在 audit 内读取。 */
    @PostMapping("/internal/audit/runs/{id}/queue")
    public Object queue(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_QUEUE_READ",body,"AUDIT_READ");
        UUID run=uuid(id);
        var request=body==null||body.isBlank()?Map.<String,Object>of():Json.MAPPER.convertValue(Json.parse(body),Map.class);
        String scope=String.valueOf(request.getOrDefault("view","page"));
        @SuppressWarnings("unchecked")
        Map<String,String> filters=(Map<String,String>)request.getOrDefault("filters",Map.of());
        Integer offset=request.get("offset") instanceof Number number?number.intValue():0;
        Integer limit=request.get("limit") instanceof Number number?number.intValue():50;
        boolean charts=Boolean.TRUE.equals(request.get("charts"));
        return guard.scoped(tenant,()->{
            store.requireRun(run);
            return switch(scope){
                case "summary"->queue.summary(tenant,run,filters,charts);
                case "rows"->queue.rows(tenant,run,filters,offset,limit);
                case "legacy"->queue.legacy(tenant,run,filters);
                default->queue.page(tenant,run,filters,offset==null?0:offset,limit==null?50:limit);
            };
        });
    }

    /** 结果分页：与宿主旧查询同一排序/筛选口径，返回既有 {rows,total,offset,limit} 形状。 */
    @GetMapping("/internal/audit/runs/{id}/results/page")
    public Object resultsPage(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestParam(value="offset",required=false) String offset,
            @RequestParam(value="limit",required=false) String limit,
            @RequestParam(value="q",required=false) String q){
        String path="/internal/audit/runs/"+id+"/results/page";
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_RESULT_LIST",path,"AUDIT_READ");
        UUID run=uuid(id);
        int from=number(offset,0),size=number(limit,50);
        String search=q==null?"":q;
        if(from<0||size<1||size>200||search.length()>120)throw AuditApiException.validation("分页范围无效");
        return guard.scoped(tenant,()->{
            store.requireRun(run);
            requirePublished(run);
            String match=search.isEmpty()?"":" and position(? in tracking_id)>0";
            var args=new java.util.ArrayList<Object>();
            args.add(run);if(!search.isEmpty())args.add(search);args.add(size);args.add(from);args.add(run);
            var rows=store.jdbc().query("""
                with page as materialized (select tracking_id from shipment_result where run_id=?"""+match+"""
                 order by tracking_id limit ? offset ?)
                select s.queue_body::text from page p cross join lateral
                 (select queue_body from shipment_result where run_id=? and tracking_id=p.tracking_id limit 1) s
                order by p.tracking_id""",
                (rs,index)->Json.MAPPER.convertValue(Json.parse(rs.getString(1)),Map.class),args.toArray());
            Long total=search.isEmpty()
                ?store.jdbc().queryForObject("select completed_count from audit_run where id=?",Long.class,run)
                :store.jdbc().queryForObject("select count(*) from shipment_result where run_id=? and position(? in tracking_id)>0",
                    Long.class,run,search);
            return Map.of("rows",rows,"total",total,"offset",from,"limit",size);
        });
    }

    @GetMapping("/internal/audit/bills")
    public Object bills(
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_BILL_LIST","/internal/audit/bills","AUDIT_READ");
        return guard.scoped(tenant,()->bills.list(tenant));
    }

    @GetMapping("/internal/audit/bills/{id}")
    public Object bill(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/bills/"+id;
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_BILL_VIEW",path,"AUDIT_READ");
        UUID bill=uuid(id);
        return guard.scoped(tenant,()->bills.detail(tenant,bill));
    }

    @GetMapping("/internal/audit/bills/by-task/{task}")
    public Object billByTask(@PathVariable String task,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature){
        String path="/internal/audit/bills/by-task/"+task;
        var tenant=guard.verifyGet(envelope,signature,"AUDIT_BILL_VIEW",path,"AUDIT_READ");
        UUID taskId=uuid(task);
        return guard.scoped(tenant,()->{
            var row=bills.byTask(tenant,taskId);
            return row==null?Map.of():row;
        });
    }

    @PutMapping("/internal/audit/bills/{id}/lines")
    public Object saveLines(@PathVariable String id,
            @RequestHeader(name=EnvelopeVerifier.HEADER_ENVELOPE,required=false) String envelope,
            @RequestHeader(name=EnvelopeVerifier.HEADER_SIGNATURE,required=false) String signature,
            @RequestBody(required=false) String body){
        var tenant=guard.verify(envelope,signature,"AUDIT_BILL_LINES",body,"CANDIDATE_REVIEW");
        UUID bill=uuid(id);
        var request=Json.MAPPER.convertValue(Json.parse(body),LinesRequest.class);
        if(request==null||request.lines()==null)throw AuditApiException.validation("账单至少录入一行");
        return guard.scoped(tenant,()->{
            var header=bills.header(tenant,bill,false);
            if(!"READY".equals(header.get("status")))throw new IllegalArgumentException("账单候选已确认，明细不可改写");
            var lines=request.lines().stream().map(line->new BillCandidateRepository.Line(
                line.number(),line.externalLineId(),line.trackingRaw(),line.trackingNormalized(),line.fee(),
                line.kind(),line.reference(),line.grams(),line.amountCents(),line.page(),line.anchors(),line.note())).toList();
            bills.replaceLines(tenant,bill,lines);
            return bills.detail(tenant,bill);
        });
    }

    public record LineInput(Integer number,String externalLineId,String trackingRaw,String trackingNormalized,
            String fee,String kind,String reference,int grams,int amountCents,Integer page,String anchors,String note) {}
    public record LinesRequest(List<LineInput> lines) {}

    private void requirePublished(UUID run){
        String status=store.jdbc().queryForObject("select status from audit_run where id=?",String.class,run);
        if(!"COMPLETED".equals(status))throw new IllegalStateException("批次尚未成功发布，请查看任务状态或最后成功批次");
    }
    private static UUID uuid(String value){
        try{return UUID.fromString(value);}
        catch(RuntimeException failure){throw AuditApiException.validation("标识无效");}
    }
    private static int number(String value,int fallback){
        if(value==null||value.isBlank())return fallback;
        try{return Integer.parseInt(value.trim());}
        catch(NumberFormatException failure){throw AuditApiException.validation("分页参数必须是整数");}
    }
}
