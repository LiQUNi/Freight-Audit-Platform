package com.example.freightaudit.audit.ingestion;

import static com.example.freightaudit.audit.Json.*;
import com.example.freightaudit.audit.document.RemoteDocumentClient;
import com.example.freightaudit.audit.reconciliation.BillCandidateRepository;
import com.example.freightaudit.audit.reconciliation.ParcelRelationRepository;
import com.example.freightaudit.audit.reconciliation.TrackingId;
import com.example.freightaudit.audit.security.TenantAccess;
import com.example.freightaudit.audit.security.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.stereotype.Service;

/**
 * D07: a received bill original (PDF or ordered images) is parsed by document;
 * the reviewer types the lines from the original, selects the supporting words and
 * only then are charge facts written. V3-04-D：页/文字证据只读 document。
 */
@Service
public class BillCandidateImportService {
    private final ParcelRelationRepository relations;
    private final BillCandidateRepository bills;
    private final ParcelRelationImportService importer;
    private final TenantAccess access;
    private final RemoteDocumentClient documents;
    public BillCandidateImportService(ParcelRelationRepository relations,BillCandidateRepository bills,
            ParcelRelationImportService importer,TenantAccess access,RemoteDocumentClient documents){
        this.relations=relations;this.bills=bills;this.importer=importer;this.access=access;this.documents=documents;
    }

    public record LineInput(Integer lineNumber,String externalLineId,String tracking,String feeCode,String lineKind,
            String referenceLine,Integer billedGrams,Integer amountCents,Integer sourcePage,List<String> anchorIds,String note) {}
    public record LinesRequest(List<LineInput> lines) {}

    /* ---------- line review ---------- */

    public Map<String,Object> saveLines(UUID bill,LinesRequest request){
        var tenant=access.current();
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
                if(candidate==null)throw new IllegalArgumentException(prefix+"该账单候选没有原件页，请填写人工录入依据");
                JsonNode available=pageAnchors.computeIfAbsent(page,key->anchors(tenant,candidate,key,prefix));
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

    /** 页与文字位置只从 document 读取；缺失页按用户输入错误拒绝，不可达按服务不可用。 */
    private JsonNode anchors(TenantContext tenant,UUID candidate,int page,String prefix){
        if(documents==null||!documents.configured())
            throw new IllegalStateException("document 远程访问未配置，无法校验原件依据");
        var reply=documents.candidatePages(tenant,candidate);
        if(reply.status()==404)throw new IllegalArgumentException(prefix+"所选页码不在当前账单原件中");
        if(reply.status()<200||reply.status()>=300)
            throw new IllegalStateException("无法读取账单原件页（document "+reply.status()+"）");
        var pages=parse(new String(reply.body(),StandardCharsets.UTF_8));
        for(var item:pages)if(n(item,"page_number").intValue()==page)return parse(s(item,"anchors"));
        throw new IllegalArgumentException(prefix+"所选页码不在当前账单原件中");
    }

    /* ---------- confirmation ---------- */

    public Map<String,Object> confirm(UUID bill){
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
            if(document==null)throw new IllegalArgumentException("该账单候选缺少原件引用，不能确认");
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

    private static String sha256Text(String text){
        try{
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
