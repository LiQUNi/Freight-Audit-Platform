package com.example.freightaudit.dispute.domain;

import com.example.freightaudit.dispute.Json;
import com.example.freightaudit.dispute.domain.mapper.ClaimBindingMapper;
import com.example.freightaudit.dispute.domain.mapper.EventWriteMapper;
import com.example.freightaudit.dispute.security.TenantContext;
import com.example.freightaudit.dispute.security.TenantTransactions;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * 索赔准入绑定（05-04）：claimKey 至多建一案，attemptKey 幂等重试。
 * PENDING_BIND/RELEASE_PENDING 不会自动过期，由 {@link BindingRetryWorker} 显式重试收敛；
 * 本表只记准入事实，不是金额账本。
 */
@Repository
public class ClaimBindingRepository {
    private final ClaimBindingMapper bindings;
    private final EventWriteMapper events;
    private final TenantTransactions transactions;
    public ClaimBindingRepository(ClaimBindingMapper bindings,EventWriteMapper events,TenantTransactions transactions){
        this.bindings=bindings;this.events=events;this.transactions=transactions;
    }

    public record Binding(String claimKey,String attemptKey,UUID caseId,UUID allocationId,long sourceVersion,
            String state,String releaseReason) {}

    /** claimKey 覆盖 space+收费行+义务+尝试：同 attempt 重发得到同一案件，换 key 不能绕过准入。 */
    public static String claimKey(String space,String line,String obligation,String attemptKey){
        return "sha256:"+com.example.freightaudit.dispute.security.IdentityDirectory.sha256(
            (space+"|"+line+"|"+obligation+"|"+attemptKey).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public Binding byAttempt(TenantContext tenant,String attemptKey){
        return transactions.read(tenant,()->binding(bindings.byAttempt(tenant.tenant(),attemptKey)));
    }

    public Binding byClaim(TenantContext tenant,String claimKey){
        return transactions.read(tenant,()->binding(bindings.byClaim(tenant.tenant(),claimKey)));
    }

    public List<Binding> byCase(TenantContext tenant,UUID caseId){
        return transactions.read(tenant,()->bindings.byCase(tenant.tenant(),caseId).stream()
            .map(ClaimBindingRepository::map).toList());
    }

    /** 建案事务内写 PENDING_BIND：与差额/占用/案件一起提交，绑定结果单独收敛。 */
    public void insert(TenantContext tenant,String claimKey,String attemptKey,UUID caseId,UUID allocationId,
            long sourceVersion,String guardToken){
        bindings.insertBinding(tenant.tenant(),claimKey,attemptKey,caseId,allocationId,sourceVersion,guardToken);
        bindings.ensureWork(tenant.tenant());
    }

    public void markBound(TenantContext tenant,String claimKey){
        bindings.markBound(tenant.tenant(),claimKey);
        clearWork(tenant);
    }
    public void markReleasePending(TenantContext tenant,String claimKey,String reason){
        bindings.markReleasePending(tenant.tenant(),claimKey,text(reason,200));
        bindings.ensureWork(tenant.tenant());
    }
    public void markReleased(TenantContext tenant,String claimKey){
        bindings.markReleased(tenant.tenant(),claimKey);
        clearWork(tenant);
    }

    /** 空间不再有待办时从重试队列删除；仍有待办则保留。 */
    public void clearWork(TenantContext tenant){
        bindings.clearWork(tenant.tenant());
    }
    /** 后台重试用：在系统事务内清除该空间的待办标记。 */
    public void clearWorkFor(String space){
        bindings.clearWork(space);
    }

    public List<Map<String,Object>> pending(TenantContext tenant,String state,int limit){
        return transactions.read(tenant,()->bindings.pending(tenant.tenant(),state,limit));
    }

    public void event(TenantContext tenant,String action,String resource,Object detail){
        transactions.write(tenant,()->{
            events.insert(tenant.tenant(),tenant.actor(),action,resource,Json.write(detail));
            return null;
        });
    }

    /** 后台重试按空间逐条处理；待办空间来自 binding_work（只含空间标识，可被运行账号枚举）。 */
    public List<String> spacesWithPending(){
        return bindings.spacesWithPending();
    }

    private static Binding binding(Map<String,Object> row){
        return row==null?null:map(row);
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
