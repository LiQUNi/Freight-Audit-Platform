package com.example.freightaudit.dispute.domain;

import com.example.freightaudit.dispute.Json;
import com.example.freightaudit.dispute.security.TenantContext;
import com.example.freightaudit.dispute.security.TenantTransactions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 索赔准入绑定（05-04）：claimKey 至多建一案，attemptKey 幂等重试。
 * PENDING_BIND/RELEASE_PENDING 不会自动过期，由 {@link BindingRetryWorker} 显式重试收敛；
 * 本表只记准入事实，不是金额账本。
 */
@Repository
public class ClaimBindingRepository {
    private final JdbcTemplate db;
    private final TenantTransactions transactions;
    public ClaimBindingRepository(JdbcTemplate db,TenantTransactions transactions){
        this.db=db;this.transactions=transactions;
    }

    public record Binding(String claimKey,String attemptKey,UUID caseId,UUID allocationId,long sourceVersion,
            String state,String releaseReason) {}

    /** claimKey 覆盖 space+收费行+义务+尝试：同 attempt 重发得到同一案件，换 key 不能绕过准入。 */
    public static String claimKey(String space,String line,String obligation,String attemptKey){
        return "sha256:"+com.example.freightaudit.dispute.security.IdentityDirectory.sha256(
            (space+"|"+line+"|"+obligation+"|"+attemptKey).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public Binding byAttempt(TenantContext tenant,String attemptKey){
        return transactions.read(tenant,()->{
            var rows=db.queryForList("""
                select claim_key,attempt_key,case_id,allocation_id,source_version,state,release_reason
                from claim_binding where space=? and attempt_key=?
                """,tenant.tenant(),attemptKey);
            return rows.isEmpty()?null:map(rows.getFirst());
        });
    }

    public Binding byClaim(TenantContext tenant,String claimKey){
        return transactions.read(tenant,()->{
            var rows=db.queryForList("""
                select claim_key,attempt_key,case_id,allocation_id,source_version,state,release_reason
                from claim_binding where space=? and claim_key=?
                """,tenant.tenant(),claimKey);
            return rows.isEmpty()?null:map(rows.getFirst());
        });
    }

    public List<Binding> byCase(TenantContext tenant,UUID caseId){
        return transactions.read(tenant,()->db.queryForList("""
                select claim_key,attempt_key,case_id,allocation_id,source_version,state,release_reason
                from claim_binding where space=? and case_id=? order by created_at
                """,tenant.tenant(),caseId).stream().map(ClaimBindingRepository::map).toList());
    }

    /** 建案事务内写 PENDING_BIND：与差额/占用/案件一起提交，绑定结果单独收敛。 */
    public void insert(TenantContext tenant,String claimKey,String attemptKey,UUID caseId,UUID allocationId,
            long sourceVersion,String guardToken){
        db.update("""
            insert into claim_binding(space,claim_key,attempt_key,case_id,allocation_id,source_version,guard_token,state)
            values(?,?,?,?,?,?,?,'PENDING_BIND')
            """,tenant.tenant(),claimKey,attemptKey,caseId,allocationId,sourceVersion,guardToken);
        db.update("insert into binding_work(space) values(?) on conflict do nothing",tenant.tenant());
    }

    public void markBound(TenantContext tenant,String claimKey){
        db.update("update claim_binding set state='BOUND',updated_at=now() where space=? and claim_key=? and state='PENDING_BIND'",
            tenant.tenant(),claimKey);
        clearWork(tenant);
    }
    public void markReleasePending(TenantContext tenant,String claimKey,String reason){
        db.update("""
            update claim_binding set state='RELEASE_PENDING',release_reason=?,updated_at=now()
            where space=? and claim_key=? and state in ('PENDING_BIND','BOUND')
            """,text(reason,200),tenant.tenant(),claimKey);
        db.update("insert into binding_work(space) values(?) on conflict do nothing",tenant.tenant());
    }
    public void markReleased(TenantContext tenant,String claimKey){
        db.update("update claim_binding set state='RELEASED',updated_at=now() where space=? and claim_key=? and state='RELEASE_PENDING'",
            tenant.tenant(),claimKey);
        clearWork(tenant);
    }

    /** 空间不再有待办时从重试队列删除；仍有待办则保留。 */
    private void clearWork(TenantContext tenant){
        db.update("""
            delete from binding_work w where w.space=? and not exists(
              select 1 from claim_binding b where b.space=w.space and b.state in ('PENDING_BIND','RELEASE_PENDING'))
            """,tenant.tenant());
    }

    public List<Map<String,Object>> pending(TenantContext tenant,String state,int limit){
        return transactions.read(tenant,()->db.queryForList("""
            select claim_key,attempt_key,case_id,allocation_id,source_version,state,release_reason
            from claim_binding where space=? and state=? order by created_at limit ?
            """,tenant.tenant(),state,limit));
    }

    public void event(TenantContext tenant,String action,String resource,Object detail){
        transactions.write(tenant,()->{
            db.update("insert into dispute_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",
                tenant.actor(),action,resource,Json.write(detail),tenant.tenant());
            return null;
        });
    }

    /** 后台重试按空间逐条处理；待办空间来自 binding_work（只含空间标识，可被运行账号枚举）。 */
    public List<String> spacesWithPending(){
        return db.queryForList("select space from binding_work order by created_at limit 50",String.class);
    }

    private static Binding map(Map<String,Object> row){
        return new Binding(String.valueOf(row.get("claim_key")),String.valueOf(row.get("attempt_key")),
            uuid(row.get("case_id")),uuid(row.get("allocation_id")),
            ((Number)row.get("source_version")).longValue(),String.valueOf(row.get("state")),
            row.get("release_reason")==null?null:String.valueOf(row.get("release_reason")));
    }
    static UUID uuid(Object value){
        if(value==null)return null;
        return value instanceof UUID id?id:UUID.fromString(String.valueOf(value));
    }
    private static String text(String value,int max){
        if(value==null)return "";
        String clean=value.strip();
        return clean.length()>max?clean.substring(0,max):clean;
    }
}
