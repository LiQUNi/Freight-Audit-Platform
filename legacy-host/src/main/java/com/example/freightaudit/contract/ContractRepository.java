package com.example.freightaudit.contract;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.contract.mapper.ContractWriteMapper;
import com.example.freightaudit.contract.mapper.RateAttachmentMapper;
import com.example.freightaudit.security.*;
import com.example.freightaudit.ingestion.document.DocumentParser;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;

/** Contract storage for the reviewed publish workflow; every operation requires a verified tenant. */
@Repository
public class ContractRepository {
    public static final String DRAFT="DRAFT",IN_REVIEW="IN_REVIEW",RETURNED="RETURNED",PUBLISHED="PUBLISHED",WITHDRAWN="WITHDRAWN",REVISED="REVISED";
    private static final Set<String> REVISABLE=Set.of(DRAFT,RETURNED,PUBLISHED,WITHDRAWN);
    private final ContractWriteMapper writes;
    private final RateAttachmentMapper rates;
    private final TenantTransactions transactions;
    private final com.example.freightaudit.contract.mapper.ContractVersionQueryMapper versions;
    private final CandidateEvidence evidence;
    private final RateAttachmentGate rateGate;
    public ContractRepository(ContractWriteMapper writes,RateAttachmentMapper rates,TenantTransactions transactions,
            com.example.freightaudit.contract.mapper.ContractVersionQueryMapper versions,CandidateEvidence evidence,
            RateAttachmentGate rateGate){
        this.writes=writes;this.rates=rates;this.transactions=transactions;this.versions=versions;
        this.evidence=evidence;this.rateGate=rateGate;
    }
    private void requireRateConsistency(TenantContext tenant,UUID version,ContractTerms terms){
        if(rateGate!=null)rateGate.requireConsistent(tenant,version,terms);
        else TariffRateAttachmentRepository.requireConsistent(rates,tenant,version,terms);
    }

    private String role(TenantContext tenant){
        if(tenant.organization())return tenant.organizationRole();
        if(tenant.platformRole()==null)throw new org.springframework.security.access.AccessDeniedException("当前账号的平台角色未通过 identity 复核");
        return tenant.platformRole();
    }
    private void requireRole(TenantContext tenant,String message,String... allowed){
        if(!Set.of(allowed).contains(role(tenant)))throw new org.springframework.security.access.AccessDeniedException(message);
    }
    private Map<String,Object> lock(TenantContext tenant,UUID id){
        var rows=writes.contractLock(tenant.tenant(),id);
        if(rows.isEmpty())throw new IllegalArgumentException("合同不存在或当前账号无权访问");
        return rows.getFirst();
    }

    public List<Map<String,Object>> list(TenantContext tenant){
        return transactions.read(tenant,()->versions.versions(tenant.tenant()).stream().map(ContractRows::listItem).toList());
    }

    /** Count and page in one repeatable-read snapshot with the same filter fragment. */
    public Map<String,Object> search(TenantContext tenant,ContractSearchQuery filter){
        return transactions.readSnapshot(tenant,()->{
            long total=versions.count(tenant.tenant(),filter);
            var items=versions.search(tenant.tenant(),filter).stream().map(ContractRows::listItem).toList();
            var out=new LinkedHashMap<String,Object>();
            out.put("items",items);
            out.put("total",total);
            out.put("offset",filter.offset());
            out.put("limit",filter.limit());
            return out;
        });
    }
    public UUID draft(TenantContext tenant,UUID id,ContractTerms terms,String payload){
        terms.validate();
        return transactions.write(tenant,()->{
            requireRole(tenant,"当前角色不能录入合同草稿","OWNER","LOGISTICS","ADMIN");
            if(terms.candidateId()!=null&&writes.contractDraftCandidate(tenant.tenant(),terms.candidateId()).isEmpty())
                throw new EmptyResultDataAccessException(1);
            writes.contractInsertDraft(id,tenant.tenant(),terms.carrier(),terms.contract(),terms.route(),terms.service(),terms.currency(),
                terms.from(),terms.through(),terms.divisor(),payload,tenant.actor(),terms.candidateId());
            event(tenant,"TARIFF_DRAFT",id,Map.of("revision",1));
            return id;
        });
    }
    /** A correction creates a new draft revision; the previous revision and its evidence stay untouched. */
    public UUID revise(TenantContext tenant,UUID sourceId,ContractTerms terms){
        terms.validate();
        return transactions.write(tenant,()->{
            requireRole(tenant,"当前角色不能更正合同草稿","OWNER","LOGISTICS","ADMIN");
            var row=lock(tenant,sourceId);
            String status=(String)row.get("status");
            if(!REVISABLE.contains(status))throw new IllegalArgumentException("合同当前状态不能更正，请等待复核结果或先退回");
            var previous=ContractTerms.parse(parse(row.get("terms").toString()));
            if(!previous.carrier().equals(terms.carrier())||!previous.contract().equals(terms.contract())
                ||!previous.route().equals(terms.route())||!previous.service().equals(terms.service())||!previous.currency().equals(terms.currency()))
                throw new IllegalArgumentException("更正修订不能更换承运商、合同号、路线、服务或币种");
            UUID candidate=(UUID)row.get("candidate_id");
            if(terms.candidateId()!=null&&!terms.candidateId().equals(candidate))throw new IllegalArgumentException("更正修订须沿用原合同原件");
            UUID id=UUID.randomUUID();
            int revision=((Number)row.get("revision_no")).intValue()+1;
            writes.contractInsertRevision(id,tenant.tenant(),terms.carrier(),terms.contract(),terms.route(),terms.service(),terms.currency(),
                terms.from(),terms.through(),terms.divisor(),write(terms.toJson()),tenant.actor(),candidate,revision,sourceId);
            if(Set.of(DRAFT,RETURNED).contains(status))
                writes.contractMarkRevised(tenant.tenant(),sourceId,status);
            event(tenant,"TARIFF_REVISION",id,Map.of("from",sourceId.toString(),"revision",revision,"changes",terms.differences(previous)));
            return id;
        });
    }
    public void submit(TenantContext tenant,UUID id){
        transactions.write(tenant,()->{
            requireRole(tenant,"当前角色不能送审合同","OWNER","LOGISTICS","ADMIN");
            var row=lock(tenant,id);
            String status=(String)row.get("status");
            if(!Set.of(DRAFT,RETURNED).contains(status))throw new IllegalArgumentException("只有草稿或退回的合同可以送审");
            ContractTerms.require(parse(row.get("terms").toString()));
            int changed=writes.contractSubmit(tenant.actor(),tenant.tenant(),id,status);
            if(changed!=1)throw new ConcurrentModificationException("合同状态已变化，请刷新后重试");
            event(tenant,"TARIFF_SUBMIT",id,Map.of());
            return null;
        });
    }
    public void approve(TenantContext tenant,UUID id){
        transactions.write(tenant,()->{
            requireRole(tenant,"当前角色不能复核合同","OWNER","REVIEWER","ADMIN");
            var row=lock(tenant,id);
            if(!IN_REVIEW.equals(row.get("status")))throw new IllegalArgumentException("只有待审核的合同可以复核");
            var terms=ContractTerms.require(parse(row.get("terms").toString()));
            requireEvidence(tenant,id,row);
            requireRateConsistency(tenant,id,terms);
            int changed=writes.contractApprove(tenant.actor(),tenant.tenant(),id);
            if(changed!=1)throw new ConcurrentModificationException("合同已复核或状态已变化，请刷新后重试");
            event(tenant,"TARIFF_APPROVE",id,Map.of());
            return null;
        });
    }
    public void returnToDraft(TenantContext tenant,UUID id,String reason){
        String note=Objects.toString(reason,"").strip();
        if(note.length()<4||note.length()>500)throw new IllegalArgumentException("退回请填写4至500字的具体理由");
        transactions.write(tenant,()->{
            requireRole(tenant,"当前角色不能退回合同","OWNER","REVIEWER","ADMIN");
            var row=lock(tenant,id);
            if(!IN_REVIEW.equals(row.get("status")))throw new IllegalArgumentException("只有待审核的合同可以退回");
            int changed=writes.contractReturnToDraft(tenant.actor(),note,tenant.tenant(),id);
            if(changed!=1)throw new ConcurrentModificationException("合同状态已变化，请刷新后重试");
            event(tenant,"TARIFF_RETURN",id,Map.of("reason",note));
            return null;
        });
    }
    public void publish(TenantContext tenant,UUID id){
        transactions.write(tenant,()->{
            requireRole(tenant,"当前角色不能发布合同","OWNER","MANAGER","ADMIN");
            writes.contractLockTenant(tenant.tenant());
            var rows=writes.contractLock(tenant.tenant(),id);
            if(rows.isEmpty())throw new IllegalArgumentException("发布失败，请核实生效区间及当前版本状态");
            var row=rows.getFirst();
            if(!IN_REVIEW.equals(row.get("status")))throw new IllegalArgumentException("只有待审核的合同可以发布，请先送审");
            var terms=ContractTerms.require(parse(row.get("terms").toString()));
            requireEvidence(tenant,id,row);
            requireRateConsistency(tenant,id,terms);
            if(row.get("reviewed_at")==null)throw new IllegalArgumentException("请先完成当前修订的复核");
            int changed=writes.contractPublish(tenant.actor(),id,tenant.tenant());
            if(changed!=1)throw new IllegalArgumentException("发布失败：已有重叠生效日期的已发布版本，请先撤回旧版本");
            event(tenant,"TARIFF_PUBLISH",id,Map.of());
            return null;
        });
    }
    public void withdraw(TenantContext tenant,UUID id){
        transactions.write(tenant,()->{
            requireRole(tenant,"当前角色不能撤回合同","OWNER","MANAGER","ADMIN");
            int changed=writes.contractWithdraw(tenant.actor(),tenant.tenant(),id);
            if(changed!=1)throw new IllegalArgumentException("只有已发布的合同可以撤回");
            event(tenant,"TARIFF_WITHDRAW",id,Map.of());
            return null;
        });
    }
    private void requireEvidence(TenantContext tenant,UUID id,Map<String,Object> row){
        if(!Boolean.TRUE.equals(row.get("evidence_required")))return;
        if(writes.contractCountEvidence(tenant.tenant(),id,String.valueOf(row.get("terms")))==0)
            throw new IllegalArgumentException("请先完成当前合同全部字段的证据复核");
    }

    public Map<String,Object> reviewDetails(TenantContext tenant,UUID version){
        return transactions.readSnapshot(tenant,()->{
            var row=versionForReview(tenant,version,false);
            var result=new LinkedHashMap<String,Object>(row);
            result.put("termsHash",com.example.freightaudit.ingestion.AuditStore.hash(row.get("terms").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            result.put("fields",ContractFieldEvidence.FIELDS);
            String kind=(String)row.get("source_kind");
            result.put("sourceKind",kind);
            if("DOCX".equals(kind)){
                result.put("pages",List.of());
                result.put("blocks",evidence.blocks(tenant,(UUID)row.get("candidate_id")));
            }else result.put("pages",evidence.pages(tenant,(UUID)row.get("candidate_id")));
            result.put("reviews",writes.contractReviews(tenant.tenant(),version));
            return result;
        });
    }
    public UUID review(TenantContext tenant,UUID version,ContractFieldEvidence.Review request){
        return transactions.write(tenant,()->{
            requireRole(tenant,"当前成员无合同字段复核权限","OWNER","MANAGER","ADMIN","REVIEWER");
            var row=versionForReview(tenant,version,true);
            if(!Set.of(DRAFT,RETURNED,IN_REVIEW).contains(row.get("status")))
                throw new IllegalArgumentException("已发布或已撤回合同的复核记录不可改写");
            if(row.get("reviewed_at")!=null)throw new IllegalArgumentException("当前修订已复核，请退回后重新送审");
            String hash=com.example.freightaudit.ingestion.AuditStore.hash(row.get("terms").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if(request==null||!hash.equals(request.termsHash()))throw new ConcurrentModificationException("合同内容已变化，请刷新后重新复核");
            if(!request.confirmed())throw new IllegalArgumentException("请确认已对照原件逐项核对字段与人工补录依据");
            UUID candidate=(UUID)row.get("candidate_id");
            String kind=(String)row.get("source_kind");
            var items="DOCX".equals(kind)
                ?ContractFieldEvidence.validateBlocks(parse(row.get("terms").toString()),request.items(),evidence.blocks(tenant,candidate))
                :"IMAGE".equals(kind)
                    ?ContractFieldEvidence.validateImages(parse(row.get("terms").toString()),request.items(),evidence.pages(tenant,candidate))
                    :ContractFieldEvidence.validate(parse(row.get("terms").toString()),request.items(),evidence.pages(tenant,candidate));
            UUID id=UUID.randomUUID();
            writes.contractInsertReview(id,tenant.tenant(),version,candidate,String.valueOf(row.get("terms")),
                (String)row.get("source_hash"),write(items),tenant.actor(),kind);
            event(tenant,"TARIFF_FIELD_REVIEW",version,Map.of("review",id,"fields",items.size(),"manual",items.stream().filter(i->i.get("mode").equals("MANUAL")).count(),"sourceKind",kind));
            return id;
        });
    }
    private Map<String,Object> versionForReview(TenantContext tenant,UUID version,boolean lock){
        var rows=writes.contractVersionForReview(tenant.tenant(),version,lock);
        if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
        var row=rows.getFirst();
        if(!Boolean.TRUE.equals(row.get("evidence_required"))||!row.get("parse_status").equals("READY"))
            throw new IllegalArgumentException("该合同为兼容版本，无逐页字段复核；请上传原件建立新草稿");
        return row;
    }
    public UUID candidate(TenantContext tenant,String hash,String source,Map<String,Map<String,String>> fields,String model,String prompt,byte[] bytes,String filename){
        return candidate(tenant,hash,source,fields,model,prompt,bytes,filename,null);
    }
    public UUID candidate(TenantContext tenant,String hash,String source,Map<String,Map<String,String>> fields,String model,String prompt,byte[] bytes,String filename,DocumentParser.Parsed parsed){
        return transactions.write(tenant,()->{
            UUID id=UUID.randomUUID();
            writes.contractInsertCandidate(id,tenant.tenant(),tenant.actor(),hash,source,write(fields),model,prompt,filename,bytes,
                parsed==null?"LEGACY":parsed.status,parsed==null?"":parsed.reason,write(parsed==null?Map.of():parsed.metrics));
            if(parsed!=null)for(var page:parsed.pages){
                try{
                    byte[] image=Files.readAllBytes(page.image());
                    writes.contractInsertPage(tenant.tenant(),id,page.number(),page.width(),page.height(),page.method(),
                        page.text(),page.anchors(),image);
                }catch(IOException e){throw new UncheckedIOException(e);}
            }
            event(tenant,"TARIFF_EXTRACT",id,Map.of("fields",fields.size(),"parseStatus",parsed==null?"LEGACY":parsed.status,"pages",parsed==null?0:parsed.pages.size()));
            return id;
        });
    }
    public List<Map<String,Object>> pages(TenantContext tenant,UUID candidate){
        return transactions.read(tenant,()->{
            if(writes.contractCandidateExists(tenant.tenant(),candidate).isEmpty())throw new EmptyResultDataAccessException(1);
            return writes.contractPages(tenant.tenant(),candidate);
        });
    }
    /** DOCX candidates expose paragraph/table-cell/image blocks instead of fabricated pages. */
    public UUID candidatePdfTask(TenantContext tenant,String hash,String source,String filename,DocumentParser.Parsed parsed){
        return transactions.write(tenant,()->candidatePages(tenant,hash,source,filename,"PDF",parsed.pages));
    }
    /** An ordered image group keeps its OCR pages exactly like a rendered PDF. */
    public UUID candidateImageTask(TenantContext tenant,String hash,String source,String filename,DocumentParser.Parsed parsed){
        return transactions.write(tenant,()->candidatePages(tenant,hash,source,filename,"IMAGE",parsed.pages));
    }
    private UUID candidatePages(TenantContext tenant,String hash,String source,String filename,String kind,List<DocumentParser.ParsedPage> pages){
        UUID id=candidateRow(tenant,hash,source,filename,kind);
        for(var page:pages){
            try{
                byte[] image=Files.readAllBytes(page.image());
                writes.contractInsertPage(tenant.tenant(),id,page.number(),page.width(),page.height(),page.method(),
                    page.text(),page.anchors(),image);
            }catch(IOException e){throw new UncheckedIOException(e);}
        }
        event(tenant,"TARIFF_EXTRACT",id,Map.of("fields",0,"parseStatus","READY","pages",pages.size(),"sourceKind",kind));
        return id;
    }
    public UUID candidateDocxTask(TenantContext tenant,String hash,String source,String filename,DocumentParser.ParsedDocx parsed){
        return transactions.write(tenant,()->{
            UUID id=candidateRow(tenant,hash,source,filename,"DOCX");
            for(var block:parsed.blocks){
                if(block.image()==null){
                    writes.contractInsertBlock(tenant.tenant(),id,block.number(),block.kind(),block.label(),block.text(),block.anchors());
                }else try{
                    byte[] image=Files.readAllBytes(block.image());
                    writes.contractInsertBlockImage(tenant.tenant(),id,block.number(),block.kind(),block.label(),block.text(),
                        block.anchors(),image,block.width(),block.height());
                }catch(IOException e){throw new UncheckedIOException(e);}
            }
            event(tenant,"TARIFF_EXTRACT",id,Map.of("fields",0,"parseStatus",parsed.status,"blocks",parsed.blocks.size(),"sourceKind","DOCX"));
            return id;
        });
    }
    private UUID candidateRow(TenantContext tenant,String hash,String source,String filename,String kind){
        UUID id=UUID.randomUUID();
        writes.contractInsertCandidateKind(id,tenant.tenant(),tenant.actor(),hash,source,filename,kind);
        return id;
    }
    public List<Map<String,Object>> blocks(TenantContext tenant,UUID candidate){
        return transactions.read(tenant,()->{
            if(writes.contractDocxCandidateExists(tenant.tenant(),candidate).isEmpty())throw new EmptyResultDataAccessException(1);
            return writes.contractBlocks(tenant.tenant(),candidate);
        });
    }
    public void requireBlock(TenantContext tenant,UUID candidate,int block){
        transactions.read(tenant,()->{
            if(writes.contractBlockNumber(tenant.tenant(),candidate,block).isEmpty())throw new EmptyResultDataAccessException(1);
            return null;
        });
    }
    public void blockImage(TenantContext tenant,UUID candidate,int block,OutputStream output){
        transactions.read(tenant,()->{
            var rows=writes.contractBlockImage(tenant.tenant(),candidate,block);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            byte[] image=(byte[])rows.getFirst().get("image");
            try{output.write(image);}catch(IOException e){throw new UncheckedIOException(e);}
            return null;
        });
    }
    public String candidateSourceKind(TenantContext tenant,UUID candidate){
        return transactions.read(tenant,()->{
            var rows=writes.contractSourceKind(tenant.tenant(),candidate);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            return rows.getFirst();
        });
    }
    public void requirePage(TenantContext tenant,UUID candidate,int page){
        transactions.read(tenant,()->{
            if(writes.contractPageNumber(tenant.tenant(),candidate,page).isEmpty())throw new EmptyResultDataAccessException(1);
            return null;
        });
    }
    public void pageImage(TenantContext tenant,UUID candidate,int page,OutputStream output){
        transactions.read(tenant,()->{
            var rows=writes.contractPageImage(tenant.tenant(),candidate,page);
            if(rows.isEmpty())throw new EmptyResultDataAccessException(1);
            byte[] image=(byte[])rows.getFirst().get("image");
            try{output.write(image);}catch(IOException e){throw new UncheckedIOException(e);}
            return null;
        });
    }
    private void event(TenantContext tenant,String action,UUID id,Object detail){
        writes.contractEvent(tenant.actor(),action,id.toString(),write(detail),tenant.tenant());
    }
}
