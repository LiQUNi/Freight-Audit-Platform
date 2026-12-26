package com.example.freightaudit.audit.domain;

import static com.example.freightaudit.audit.Json.write;

import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.TenantScope;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 源事实变更（04-B 最小载体：补收/冲销调整的建立与确认/驳回）。
 * 与 ClaimGuardRepository 共用同一把“收费行行锁 + 生效许可检查”，
 * 因此 acquire 与源变更在真实并发下串行收敛，不存在“检查后写入”的空窗。
 */
@Repository
public class SourceMutationRepository {
    private final JdbcTemplate db;
    private final TenantScope scope;
    public SourceMutationRepository(JdbcTemplate db,TenantScope scope){this.db=db;this.scope=scope;}

    public Map<String,Object> addAdjustment(TenantContext tenant,UUID lineId,JsonNode body){
        String sourceRevision=uuid(body,"sourceRevisionId",true);
        String targetRevision=uuid(body,"targetRevisionId",false);
        BigDecimal amount=money(body,"amount");
        String reference=body.path("referenceLine").asText("");
        if(reference.length()>120)throw AuditApiException.validation("引用行号不能超过 120 字");
        return scope.write(tenant,()->{
            long version=lockLine(tenant,lineId);
            int owned=db.queryForObject("""
                select count(*) from charge_revision where space=? and id=? and charge_line_id=?
                """,Integer.class,tenant.space(),UUID.fromString(sourceRevision),lineId);
            if(owned==0)throw AuditApiException.validation("来源修订不属于该稳定收费行");
            requireNoActiveClaim(tenant,lineId);
            UUID id=UUID.randomUUID();
            db.update("""
                insert into charge_adjustment(id,space,source_revision_id,target_revision_id,state,amount,reference_line,created_by)
                values(?,?,?,?,'PENDING',?,?,?)
                """,id,tenant.space(),UUID.fromString(sourceRevision),
                targetRevision==null?null:UUID.fromString(targetRevision),amount,
                reference.isBlank()?null:reference,tenant.actor());
            long next=bumpVersion(tenant,lineId);
            event(tenant,"ADJUSTMENT_CREATED",id.toString(),Map.of("line",lineId.toString(),
                "amount",amount.toPlainString(),"sourceVersion",next));
            var out=new LinkedHashMap<String,Object>();
            out.put("adjustmentId",id.toString());
            out.put("state","PENDING");
            out.put("sourceVersion",next);
            return out;
        });
    }

    public Map<String,Object> resolveAdjustment(TenantContext tenant,UUID adjustmentId,String state){
        if(!Set.of("CONFIRMED","REJECTED").contains(state))
            throw AuditApiException.validation("调整状态只接受 CONFIRMED/REJECTED");
        return scope.write(tenant,()->{
            var found=db.queryForList("""
                select a.id,a.state,r.charge_line_id from charge_adjustment a
                join charge_revision r on r.space=a.space and r.id=a.source_revision_id
                where a.space=? and a.id=?
                """,tenant.space(),adjustmentId);
            if(found.isEmpty())throw AuditApiException.notFound("调整记录不可见");
            UUID line=found.getFirst().get("charge_line_id") instanceof UUID id?id
                :UUID.fromString(String.valueOf(found.getFirst().get("charge_line_id")));
            lockLine(tenant,line);
            var locked=db.queryForList("select state from charge_adjustment where space=? and id=? for update",
                tenant.space(),adjustmentId);
            if(locked.isEmpty())throw AuditApiException.notFound("调整记录不可见");
            String prior=String.valueOf(locked.getFirst().get("state"));
            if(!prior.equals(state)){
                if(!"PENDING".equals(prior))throw AuditApiException.inactive("调整已处理，不能重复确认或驳回");
                requireNoActiveClaim(tenant,line);
                db.update("update charge_adjustment set state=?,updated_at=now() where space=? and id=? and state='PENDING'",
                    state,tenant.space(),adjustmentId);
                event(tenant,"ADJUSTMENT_RESOLVED",adjustmentId.toString(),Map.of("state",state));
            }
            long next=bumpVersion(tenant,line);
            var out=new LinkedHashMap<String,Object>();
            out.put("adjustmentId",adjustmentId.toString());
            out.put("state",state);
            out.put("sourceVersion",next);
            return out;
        });
    }

    /* ---------- helpers ---------- */

    private long lockLine(TenantContext tenant,UUID lineId){
        var rows=db.queryForList("select source_version from charge_line where space=? and id=? for update",
            Long.class,tenant.space(),lineId);
        if(rows.isEmpty())throw AuditApiException.notFound("稳定收费行不可见");
        return rows.getFirst();
    }
    private void requireNoActiveClaim(TenantContext tenant,UUID lineId){
        db.update("""
            update source_claim_guard set state='EXPIRED',updated_at=now()
            where space=? and charge_line_id=? and state='ACTIVE' and expires_at<=now()
            """,tenant.space(),lineId);
        int active=db.queryForObject("""
            select count(*) from source_claim_guard
            where space=? and charge_line_id=? and state in ('ACTIVE','BOUND')
            """,Integer.class,tenant.space(),lineId);
        if(active>0)throw AuditApiException.sourceConflict("该收费存在生效中的索赔准入，源事实变更被拒绝");
    }
    private long bumpVersion(TenantContext tenant,UUID lineId){
        return db.queryForObject("""
            update charge_line set source_version=source_version+1 where space=? and id=? returning source_version
            """,Long.class,tenant.space(),lineId);
    }
    private static String uuid(JsonNode body,String field,boolean required){
        String value=body.path(field).asText("");
        if(value.isBlank()){
            if(required)throw AuditApiException.validation(field+" 不能为空");
            return null;
        }
        try{return UUID.fromString(value).toString();}
        catch(RuntimeException failure){throw AuditApiException.validation(field+" 不是有效标识");}
    }
    private static BigDecimal money(JsonNode body,String field){
        String value=body.path(field).asText("");
        BigDecimal amount;
        try{amount=new BigDecimal(value);}
        catch(NumberFormatException failure){throw AuditApiException.validation(field+" 不是有效金额");}
        if(amount.signum()<0)throw AuditApiException.validation("调整金额不能为负");
        if(amount.scale()>2)throw AuditApiException.validation("调整金额最多两位小数");
        if(amount.precision()>18)throw AuditApiException.validation("调整金额过大");
        return amount;
    }
    private void event(TenantContext tenant,String action,String resource,Object detail){
        db.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
            tenant.actor(),action,resource,write(detail),tenant.space());
    }
}
