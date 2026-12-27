package com.example.freightaudit.dispute.domain;

import com.example.freightaudit.dispute.Json;
import com.example.freightaudit.dispute.auditremote.AuditAuthorityClient;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.TenantContext;
import com.example.freightaudit.dispute.security.TenantTransactions;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.ConcurrentModificationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * LEGACY 案件（UPS 页面流程）：来源事实来自 audit 结果快照，金额/币种在首次建案时物化后冻结（A 报告 C1）。
 * 旧语义原样保留：open 幂等、edit 仅 PENDING_REVIEW、submit 幂等且禁止经办人自审；
 * 登记指纹只接受 audit 提供的 claimFingerprint，本库不重算（C2）。
 */
@Repository
public class LegacyCaseRepository {
    private final JdbcTemplate db;
    private final TenantTransactions transactions;
    private final AuditAuthorityClient audit;
    public LegacyCaseRepository(JdbcTemplate db,TenantTransactions transactions,AuditAuthorityClient audit){
        this.db=db;this.transactions=transactions;this.audit=audit;
    }

    /** open：audit 结果快照通过后才建案；同一 run+tracking 幂等返回原记录。 */
    public Map<String,Object> open(TenantContext tenant,UUID run,String tracking){
        if(run==null||tracking==null||tracking.isBlank())
            throw new IllegalArgumentException("缺少复算批次或运单号");
        var snapshot=audit.resultSnapshot(tenant,run,tracking);
        if(!"COMPLETED".equals(snapshot.path("runStatus").asText("")))
            throw new IllegalArgumentException("仅可审核成功发布的批次");
        if(snapshot.path("qualityIssues").isArray()&&!snapshot.path("qualityIssues").isEmpty())
            throw new IllegalArgumentException("原始账单存在数据质量问题，请补充或修正凭证后重新核验");
        BigDecimal recoverable=decimal(snapshot,"recoverable");
        if(recoverable==null||recoverable.signum()<=0)
            throw new IllegalArgumentException("缺少可核实的正向争议金额");
        String currency=snapshot.path("currency").asText("");
        String digest=snapshot.path("claimFingerprint").asText("");
        UUID id=UUID.randomUUID();
        transactions.write(tenant,()->{
            db.update("""
                insert into dispute_case(id,run_id,tracking_id,space,requested_amount,requested_currency,
                 evidence_digest,origin)
                values(?,?,?,?,?,?,?, 'RUNTIME') on conflict(run_id,tracking_id) do nothing
                """,id,run,tracking,tenant.tenant(),recoverable,currency.isEmpty()?null:currency,
                digest.matches("^[0-9a-f]{64}$")?digest:null);
            return null;
        });
        return row(tenant,id,run,tracking);
    }

    public void edit(TenantContext tenant,UUID id,long version,String draft){
        if(draft==null||draft.isBlank()||draft.length()>20000)
            throw new IllegalArgumentException("草稿长度无效");
        transactions.write(tenant,()->{
            int updated=db.update("""
                update dispute_case set draft=?,draft_by=?,returned_reason=null,version=version+1,updated_at=now()
                where space=? and id=? and version=? and status='PENDING_REVIEW' and case_source='LEGACY'
                """,draft,tenant.actor(),tenant.tenant(),id,version);
            if(updated!=1)throw new ConcurrentModificationException("草稿已被修改或已登记提交，请刷新");
            event(tenant,"DRAFT_SAVED",id.toString(),Map.of("version",version+1,
                "sha256",com.example.freightaudit.dispute.security.IdentityDirectory.sha256(
                    draft.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
            return null;
        });
    }

    /** submit：DISPUTE_SENT 幂等；企业案件须另一人审核；指纹由 audit 提供，冲突即拒绝。 */
    public void submit(TenantContext tenant,UUID id,long version){
        transactions.write(tenant,()->{
            var rows=db.queryForList("select * from dispute_case where space=? and id=? for update",tenant.tenant(),id);
            if(rows.isEmpty())throw DisputeApiException.notFound("记录不存在");
            var record=rows.getFirst();
            if(!"LEGACY".equals(record.get("case_source")))
                throw new IllegalArgumentException("关系案件请在案件页送审");
            if("DISPUTE_SENT".equals(record.get("status")))return null;
            if(((Number)record.get("version")).longValue()!=version)
                throw new ConcurrentModificationException("审核版本冲突，请刷新");
            if(record.get("draft")==null||record.get("draft").toString().isBlank())
                throw new IllegalArgumentException("请先保存已复核的函件");
            if(tenant.organization()&&(record.get("returned_reason")!=null
                ||tenant.actor().equals(record.get("draft_by"))))
                throw new IllegalArgumentException("企业案件须由经办人补齐材料，交另一人审核");
            UUID run=(UUID)record.get("run_id");
            String tracking=(String)record.get("tracking_id");
            var snapshot=audit.resultSnapshot(tenant,run,tracking);
            String fingerprint=snapshot.path("claimFingerprint").asText("");
            if(!fingerprint.matches("^[0-9a-f]{64}$"))
                throw DisputeApiException.unavailable("audit 未提供登记指纹，已拒绝登记");
            int inserted=db.update("""
                insert into claim_registration(space,fingerprint,case_id) values(?,?,?) on conflict do nothing
                """,tenant.tenant(),fingerprint,id);
            if(inserted!=1)throw new ConcurrentModificationException("相同凭证已登记，请查看处理历史");
            db.update("""
                update dispute_case set status='DISPUTE_SENT',approved_by=?,version=version+1,updated_at=now()
                where space=? and id=?
                """,tenant.actor(),tenant.tenant(),id);
            event(tenant,"DISPUTE_REGISTERED",id.toString(),Map.of("version",version+1,"externalDelivery","MANUAL"));
            return null;
        });
    }

    /** 函件下载与模型生成所需事实：只暴露本域记录，来源事实由宿主另行取 audit 结果。 */
    public Map<String,Object> letterData(TenantContext tenant,UUID id){
        return transactions.read(tenant,()->{
            var rows=db.queryForList("""
                select id,run_id,tracking_id,status,version,draft,draft_by,created_by,requested_amount,requested_currency
                from dispute_case where space=? and id=? and case_source='LEGACY'
                """,tenant.tenant(),id);
            if(rows.isEmpty())throw DisputeApiException.notFound("记录不存在");
            var out=new LinkedHashMap<String,Object>(rows.getFirst());
            out.put("draft",out.get("draft")==null?"":out.get("draft"));
            return out;
        });
    }

    private Map<String,Object> row(TenantContext tenant,UUID id,UUID run,String tracking){
        return transactions.read(tenant,()->{
            var rows=db.queryForList("select * from dispute_case where space=? and run_id=? and tracking_id=?",
                tenant.tenant(),run,tracking);
            if(rows.isEmpty())throw DisputeApiException.notFound("记录不存在");
            return rows.getFirst();
        });
    }
    private void event(TenantContext tenant,String action,String id,Object detail){
        db.update("insert into dispute_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,id,Json.write(detail),tenant.tenant());
    }
    private static BigDecimal decimal(com.fasterxml.jackson.databind.JsonNode node,String field){
        String value=node.path(field).asText("");
        if(value.isBlank())return null;
        try{return new BigDecimal(value);}
        catch(NumberFormatException failure){throw new IllegalArgumentException("来源快照金额无效");}
    }
}
