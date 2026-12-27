package com.example.freightaudit.ingestion;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.boundary.DocumentIntake;
import com.example.freightaudit.contract.DocumentTaskRepository;
import com.example.freightaudit.contract.DocumentTaskService;
import com.example.freightaudit.reconciliation.*;
import com.example.freightaudit.security.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * D07: a received bill original (PDF or ordered images) is parsed by the same
 * bounded worker as contracts. The reviewer types the lines from the original,
 * selects the supporting words and only then are charge facts written.
 */
@Service
public class BillCandidateImportService {
    private final ParcelRelationRepository relations;
    private final BillCandidateRepository bills;
    private final DocumentTaskRepository tasks;
    private final DocumentIntake uploads;
    private final ParcelRelationImportService importer;
    private final TenantAccess access;
    private final com.example.freightaudit.auditremote.AuditServiceClient audit;
    private final com.example.freightaudit.auditremote.AuditReplies auditReplies;
    private final com.example.freightaudit.document.RemoteDocumentClient documents;
    public BillCandidateImportService(ParcelRelationRepository relations,BillCandidateRepository bills,
            DocumentTaskRepository tasks,DocumentIntake uploads,ParcelRelationImportService importer,TenantAccess access){
        this(relations,bills,tasks,uploads,importer,access,null,null,false,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public BillCandidateImportService(ParcelRelationRepository relations,BillCandidateRepository bills,
            DocumentTaskRepository tasks,DocumentIntake uploads,ParcelRelationImportService importer,TenantAccess access,
            com.example.freightaudit.auditremote.AuditServiceClient audit,
            com.example.freightaudit.auditremote.AuditReplies auditReplies,
            @org.springframework.beans.factory.annotation.Value("${audit.remote.enabled:false}") boolean auditRemoteEnabled,
            com.example.freightaudit.document.RemoteDocumentClient documents){
        this.relations=relations;this.bills=bills;this.tasks=tasks;this.uploads=uploads;this.importer=importer;this.access=access;
        this.audit=auditRemoteEnabled?audit:null;this.auditReplies=auditReplies;this.documents=documents;
    }
    private boolean auditRemote(){return audit!=null&&audit.enabled();}

    public record LineInput(Integer lineNumber,String externalLineId,String tracking,String feeCode,String lineKind,
            String referenceLine,Integer billedGrams,Integer amountCents,Integer sourcePage,List<String> anchorIds,String note) {}
    public record LinesRequest(List<LineInput> lines) {}

    /* ---------- receipt ---------- */

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS')")
    public Map<String,Object> upload(String carrier,String contract,String statement,List<MultipartFile> files) throws Exception {
        checkSelection(carrier,contract,statement);
        var usable=files==null?List.<MultipartFile>of():files.stream().filter(file->file!=null&&!file.isEmpty()).toList();
        if(usable.isEmpty())throw new IllegalArgumentException("请选择账单原件（PDF 或 1 至 10 张图片）");
        if(usable.size()>1&&usable.stream().anyMatch(file->DocumentTaskService.isPdf(DocumentTaskService.head(file))))
            throw new IllegalArgumentException("PDF 账单请单个上传，图片账单请按顺序多选");
        var context=new LinkedHashMap<String,Object>();
        context.put("carrier",carrier);context.put("contract",contract);context.put("statement",statement);
        if(DocumentTaskService.isPdf(DocumentTaskService.head(usable.getFirst()))){
            var file=usable.getFirst();
            if(file.getSize()>DocumentTaskService.MAX_BYTES)throw new IllegalArgumentException("账单 PDF 限 20 MiB 以内");
            Path directory=Path.of("work/document-processing");Files.createDirectories(directory);
            Path temp=Files.createTempFile(directory,"bill-",".bin");
            try(var input=file.getInputStream();var output=Files.newOutputStream(temp)){input.transferTo(output);}
            long size=Files.size(temp);
            return uploads.receive(new DocumentIntake.Receipt(DocumentTaskRepository.BILL_PDF,
                DocumentTaskService.safeName(file.getOriginalFilename()),"application/pdf",size,
                DocumentTaskService.sha256(temp),temp),context);
        }
        return uploads.receiveImages(DocumentTaskRepository.BILL_IMAGE,usable,context);
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Map<String,Object> status(UUID task){return status(access.current(),task);}
    private Map<String,Object> status(TenantContext tenant,UUID task){
        if(auditRemote()&&documents!=null&&documents.configured()){
            var reply=documents.get(tenant,"/internal/documents/tasks/"+task,"DOCUMENT_STATUS");
            if(reply.status()==404)throw new IllegalArgumentException("任务不存在");
            if(reply.status()<200||reply.status()>=300)throw new IllegalArgumentException("无法读取账单任务状态");
            var receipt=parse(new String(reply.body(),StandardCharsets.UTF_8));
            var out=new LinkedHashMap<String,Object>();
            out.put("taskId",s(receipt,"taskId"));out.put("status",s(receipt,"status"));
            out.put("progressDone",n(receipt,"progressDone").intValue());
            out.put("progressTotal",n(receipt,"progressTotal").intValue());
            String candidate=s(receipt,"id");
            out.put("diagnostic",s(receipt,"warning"));
            out.put("candidateId",candidate.isBlank()?null:candidate);
            out.put("pagesUrl",candidate.isBlank()?"":s(receipt,"pagesUrl"));
            var bill=auditReplies.object(audit.billByTask(tenant,task));
            if(!bill.isEmpty()&&bill.get("id")!=null){out.put("billId",bill.get("id"));out.put("billStatus",bill.get("status"));}
            return out;
        }
        var receipt=tasks.task(tenant,task);
        var out=new LinkedHashMap<String,Object>();
        out.put("taskId",receipt.id());out.put("status",receipt.status());
        out.put("progressDone",receipt.progressDone());out.put("progressTotal",receipt.progressTotal());
        out.put("diagnostic",DocumentTaskService.reason(receipt.diagnostic()));
        out.put("candidateId",receipt.candidateId());
        out.put("pagesUrl",receipt.candidateId()==null?"":"/api/tariffs/candidates/"+receipt.candidateId()+"/pages");
        var bill=bills.byTask(tenant,task);
        if(bill!=null){out.put("billId",bill.get("id"));out.put("billStatus",bill.get("status"));}
        return out;
    }

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public List<Map<String,Object>> list(){
        if(auditRemote())return auditReplies.list(audit.bills(access.current()));
        return bills.list(access.current());}

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Map<String,Object> detail(UUID bill){
        if(auditRemote())return auditReplies.object(audit.bill(access.current(),bill));
        return bills.detail(access.current(),bill);}

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public void source(UUID bill,OutputStream output){
        var tenant=access.current();
        if(auditRemote()){
            var detail=auditReplies.object(audit.bill(tenant,bill));
            Object candidate=detail.get("candidate_id");
            if(candidate==null||candidate.toString().isBlank())
                throw new IllegalArgumentException("该账单来源为电子表格，没有可下载的原件页");
            if(documents==null||!documents.configured())
                throw new IllegalStateException("document 远程访问未配置，无法下载原件");
            var reply=documents.get(tenant,"/internal/documents/candidates/"+candidate+"/original","DOCUMENT_DOWNLOAD");
            if(reply.status()<200||reply.status()>=300)throw new IllegalArgumentException("无法读取账单原件");
            try{output.write(reply.body());}catch(IOException e){throw new UncheckedIOException(e);}
            return;
        }
        tasks.copySource(tenant,bills.sourceDocument(tenant,bill),output);
    }

    /* ---------- line review ---------- */

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS','REVIEWER')")
    public Map<String,Object> saveLines(UUID bill,LinesRequest request){
        var tenant=access.current();
        if(auditRemote()){
            var header=auditReplies.object(audit.bill(tenant,bill));
            if(!"READY".equals(header.get("status")))throw new IllegalArgumentException("账单候选已确认，明细不可改写");
            Object candidateValue=header.get("candidate_id");
            var checked=new LinkedHashMap<>(header);
            checked.put("candidate_id",candidateValue==null?null:UUID.fromString(candidateValue.toString()));
            var lines=validate(tenant,checked,request==null?null:request.lines());
            var body=new LinkedHashMap<String,Object>();
            var rows=new ArrayList<Object>();
            for(var line:lines){
                var item=new LinkedHashMap<String,Object>();
                item.put("number",line.number());item.put("externalLineId",line.externalLineId());
                item.put("trackingRaw",line.trackingRaw());item.put("trackingNormalized",line.trackingNormalized());
                item.put("fee",line.fee());item.put("kind",line.kind());item.put("reference",line.reference());
                item.put("grams",line.grams());item.put("amountCents",line.amountCents());
                item.put("page",line.page());item.put("anchors",line.anchors());item.put("note",line.note());
                rows.add(item);
            }
            body.put("lines",rows);
            return auditReplies.object(audit.saveBillLines(tenant,bill,write(body)));
        }
        var header=bills.header(tenant,bill,false);
        if(!"READY".equals(header.get("status")))throw new IllegalArgumentException("账单候选已确认，明细不可改写");
        var lines=validate(tenant,header,request==null?null:request.lines());
        bills.replaceLines(tenant,bill,lines);
        return bills.detail(tenant,bill);
    }

    private List<BillCandidateRepository.Line> validate(TenantContext tenant,Map<String,Object> header,List<LineInput> inputs){
        UUID candidate=(UUID)header.get("candidate_id");
        if(inputs==null||inputs.isEmpty())throw new IllegalArgumentException("账单至少录入一行");
        if(inputs.size()>200)throw new IllegalArgumentException("单个账单候选最多 200 行");
        var numbers=new HashSet<Integer>();var externalIds=new HashSet<String>();
        var pageAnchors=new HashMap<Integer,JsonNode>();
        var lines=new ArrayList<BillCandidateRepository.Line>();
        for(var input:inputs){
            if(input==null)throw new IllegalArgumentException("账单单据行格式无效");
            if(input.lineNumber()==null)throw new IllegalArgumentException("每一行都需要行号");
            int number=input.lineNumber();
            if(number<1||number>200||!numbers.add(number))throw new IllegalArgumentException("行号必须为 1 至 200 且不重复");
            String prefix="第 "+number+" 行 · ";
            String raw=Objects.toString(input.tracking(),"").strip();
            String normalized=TrackingId.normalize(raw);
            if(normalized.isEmpty())throw new IllegalArgumentException(prefix+"运单号为空或格式无效");
            String externalId=Objects.toString(input.externalLineId(),"").strip();
            if(externalId.isEmpty()||externalId.length()>160)throw new IllegalArgumentException(prefix+"账单行号为空或过长");
            if(!externalIds.add(externalId))throw new IllegalArgumentException(prefix+"账单行号重复");
            String kind=Objects.toString(input.lineKind(),"ORIGINAL").strip().toUpperCase(Locale.ROOT);
            if(!Set.of("ORIGINAL","SUPPLEMENT","CREDIT").contains(kind))throw new IllegalArgumentException(prefix+"请选择原始收费、补收或冲销");
            String fee,reference="";
            if(kind.equals("ORIGINAL")){
                fee=Objects.toString(input.feeCode(),"").strip().toUpperCase(Locale.ROOT);
                if(fee.isEmpty()||fee.length()>80)throw new IllegalArgumentException(prefix+"请填写费目");
            }else{
                reference=Objects.toString(input.referenceLine(),"").strip();
                if(reference.isEmpty()||reference.length()>160)throw new IllegalArgumentException(prefix+"补收/冲销需写明原账单行号");
                fee="ADJUSTMENT";
            }
            Integer grams=input.billedGrams();
            if(grams==null||grams<0||grams>10_000_000)throw new IllegalArgumentException(prefix+"计费克必须为 0 至 1000 万的整数");
            Integer cents=input.amountCents();
            if(cents==null||Math.abs((long)cents)>100_000_000)throw new IllegalArgumentException(prefix+"金额（分）必须为整数且不超过一百万");
            if(kind.equals("ORIGINAL")&&cents<0)throw new IllegalArgumentException(prefix+"原始收费金额不能为负，冲销请选择冲销类型");
            if(kind.equals("SUPPLEMENT")&&cents<=0)throw new IllegalArgumentException(prefix+"补收金额请填写正数");
            if(kind.equals("CREDIT")&&cents>=0)throw new IllegalArgumentException(prefix+"冲销金额请填写负数");
            Integer page=input.sourcePage();
            String note=Objects.toString(input.note(),"").strip(),anchors="[]";
            if(note.length()>500)throw new IllegalArgumentException(prefix+"说明最多 500 字");
            if(page!=null){
                if(page<1||page>30)throw new IllegalArgumentException(prefix+"页码范围为 1 至 30");
                JsonNode available=pageAnchors.computeIfAbsent(page,key->{
                    try{return parse(bills.pageAnchors(tenant,candidate,key));}
                    catch(org.springframework.dao.EmptyResultDataAccessException missing){
                        throw new IllegalArgumentException(prefix+"所选页码不在当前账单原件中");
                    }
                });
                var ids=input.anchorIds()==null?List.<String>of():input.anchorIds();
                if(ids.size()>20||new HashSet<>(ids).size()!=ids.size())throw new IllegalArgumentException(prefix+"每行最多选择 20 个不同文字位置");
                var chosen=new ArrayList<JsonNode>();
                for(String id:ids){
                    JsonNode found=null;
                    for(var anchor:available)if(s(anchor,"id").equals(id)){found=anchor;break;}
                    if(found==null)throw new IllegalArgumentException(prefix+"引用位置不属于所选账单页");
                    chosen.add(found);
                }
                if(chosen.isEmpty()&&note.length()<8)throw new IllegalArgumentException(prefix+"请在原件上选择依据文字，或填写至少 8 字的人工录入依据");
                anchors=write(chosen);
            }else if(note.length()<8)throw new IllegalArgumentException(prefix+"未选择原件页时请填写至少 8 字的人工录入依据");
            lines.add(new BillCandidateRepository.Line(number,externalId,raw,normalized,fee,kind,reference,grams,cents,page,anchors,note));
        }
        return lines;
    }

    /* ---------- confirmation ---------- */

    @PreAuthorize("hasAnyRole('OWNER','ADMIN','MANAGER','LOGISTICS')")
    public Map<String,Object> confirm(UUID bill){
        if(auditRemote())return auditReplies.object(audit.confirmBill(access.current(),bill));
        var tenant=access.current();
        var prepared=relations.inWrite(tenant,()->{
            var header=bills.header(tenant,bill);
            if(!"READY".equals(header.get("status")))throw new IllegalArgumentException("该账单候选已确认，请查看对应复算输入");
            var lines=bills.lines(tenant,bill);
            if(lines.isEmpty())throw new IllegalArgumentException("请先录入并保存账单明细");
            String carrier=(String)header.get("carrier"),contract=(String)header.get("contract_number"),
                statement=(String)header.get("statement_number");
            UUID sourceInput=relations.latestInput(tenant,carrier,contract);
            if(sourceInput==null)
                throw new IllegalArgumentException("请先导入该承运商与合同的仓库交运记录；账单原件只能关联已有交运事实");
            UUID document=(UUID)header.get("source_document_id");
            String sha=sha256Text("bill\n"+bill+"\n"+lines.size()+"\n"+sourceInput);
            var manifest=MAPPER.createObjectNode().put("carrier",carrier).put("contract",contract)
                .put("statement",statement).put("billCandidate",bill.toString()).put("lines",lines.size());
            UUID dataset=relations.dataset(tenant,UUID.randomUUID(),"账单原件 "+statement,sha,write(manifest),tenant.actor());
            UUID input=relations.inputForDataset(tenant,dataset);
            if(input==null)input=relations.insertInput(tenant,dataset,carrier,contract,tenant.actor());
            int copied=relations.copyShipmentRevisions(tenant,sourceInput,input);
            if(copied==0)throw new IllegalArgumentException("原交运输入没有可复用的交运记录，请先重新导入仓库表");
            UUID run=importer.prepareRun(tenant,input,false,"BILL_CONFIRM");
            UUID stmt=relations.statement(tenant,carrier,statement);
            for(var line:lines){
                var row=new ParcelRelationImportService.BillRow(line.number(),statement,line.externalLineId(),line.trackingRaw(),
                    line.trackingNormalized(),line.fee(),line.kind(),line.reference(),line.grams(),
                    BigDecimal.valueOf(line.amountCents()).movePointLeft(2),!line.kind().equals("ORIGINAL"));
                importer.importBillRow(tenant,carrier,input,run,document,row,stmt,"账单候选");
            }
            importer.freezeAndDispatch(tenant,run,"BILL_CONFIRM");
            bills.confirmed(tenant,bill,input);
            relations.event(tenant,"BILL_CANDIDATE_CONFIRMED",bill.toString(),Map.of("input",input.toString(),
                "run",run.toString(),"lines",lines.size(),"shipments",copied));
            return new LinkedHashMap<String,Object>(Map.of("bill",bill,"id",input,"run",run,"lines",lines.size(),"shipments",copied));
        });
        importer.executePrepared(tenant,(UUID)prepared.get("id"),(UUID)prepared.get("run"));
        prepared.put("status","QUEUED");
        return prepared;
    }

    /* ---------- helpers ---------- */

    private static void checkSelection(String carrier,String contract,String statement){
        if(carrier==null||!carrier.matches("[a-zA-Z0-9_-]{1,80}"))throw new IllegalArgumentException("请选择或填写有效的承运商编号");
        if(contract==null||contract.isBlank()||contract.length()>80)throw new IllegalArgumentException("请填写合同业务号");
        if(statement==null||statement.isBlank()||statement.length()>80)throw new IllegalArgumentException("请填写账单号");
    }
    private static byte[] head(MultipartFile file){
        try(var input=file.getInputStream()){return input.readNBytes(8);}
        catch(IOException e){throw new IllegalArgumentException("无法读取上传文件");}
    }
    private static String sha256Text(String text){
        try{
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
