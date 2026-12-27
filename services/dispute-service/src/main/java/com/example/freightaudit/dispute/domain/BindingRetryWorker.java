package com.example.freightaudit.dispute.domain;

import com.example.freightaudit.dispute.auditremote.AuditAuthorityClient;
import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.TenantContext;
import com.example.freightaudit.dispute.security.TenantTransactions;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 准入绑定/释放补偿：PENDING_BIND → BOUND，RELEASE_PENDING → RELEASED。
 * 只重试本库登记的待办空间；audit 不可达时保持原状态并留待下一轮，不把失败当作成功。
 */
@Component
public class BindingRetryWorker {
    private static final Logger log=LoggerFactory.getLogger(BindingRetryWorker.class);
    private final JdbcTemplate db;
    private final ClaimBindingRepository bindings;
    private final AuditAuthorityClient audit;
    private final TenantTransactions transactions;
    private final int batch;
    private final boolean enabled;
    public BindingRetryWorker(JdbcTemplate db,ClaimBindingRepository bindings,AuditAuthorityClient audit,
            TenantTransactions transactions,@Value("${dispute.binding.batch:20}") int batch,
            @Value("${dispute.bootstrap-only:false}") boolean bootstrap){
        this.db=db;this.bindings=bindings;this.audit=audit;this.transactions=transactions;
        this.batch=batch<1?20:Math.min(batch,200);
        this.enabled=!bootstrap;
    }

    @Scheduled(fixedDelayString="${dispute.binding.retry-ms:5000}",initialDelayString="${dispute.binding.retry-ms:5000}")
    public void retry(){
        if(!enabled)return;
        List<String> spaces;
        try{
            spaces=db.queryForList("select space from binding_work order by created_at limit 50",String.class);
        }catch(RuntimeException failure){
            log.warn("绑定重试无法读取待办空间：{}",failure.getMessage());
            return;
        }
        for(String space:spaces){
            try{retrySpace(space);}
            catch(RuntimeException failure){log.warn("空间 {} 的准入绑定重试失败：{}",space,failure.getMessage());}
        }
    }

    public void retrySpace(String space){
        var tenant=new TenantContext("system",space,"SYSTEM");
        for(var row:bindings.pending(tenant,"PENDING_BIND",batch)){
            String claimKey=String.valueOf(row.get("claim_key"));
            try{
                audit.bind(tenant,claimKey,(UUID)row.get("case_id"),ClaimBindingRepository.uuid(row.get("allocation_id")));
                bindings.markBound(tenant,claimKey);
                bindings.event(tenant,"CLAIM_BOUND_RETRIED",claimKey,Map.of("case",String.valueOf(row.get("case_id"))));
            }catch(DisputeApiException failure){
                if(failure.status()>=500)return; // audit 仍不可达：整空间推迟，不逐条放大错误
                // 业务拒绝（源版本变化/已被其他案件绑定）：保留 PENDING_BIND 不伪造成功，交由人工取消。
                log.warn("空间 {} 的准入 {} 无法绑定：{}",space,claimKey,failure.getMessage());
            }
        }
        for(var row:bindings.pending(tenant,"RELEASE_PENDING",batch)){
            String claimKey=String.valueOf(row.get("claim_key"));
            try{
                audit.releaseAsSystem(space,claimKey,row.get("release_reason")==null?"案件取消":String.valueOf(row.get("release_reason")));
                bindings.markReleased(tenant,claimKey);
            }catch(DisputeApiException failure){
                if(failure.status()>=500)return;
                log.warn("空间 {} 的准入 {} 无法释放：{}",space,claimKey,failure.getMessage());
            }
        }
        transactions.system(space,()->{
            db.update("""
                delete from binding_work w where w.space=? and not exists(
                  select 1 from claim_binding b where b.space=w.space and b.state in ('PENDING_BIND','RELEASE_PENDING'))
                """,space);
            return null;
        });
    }
}
