package com.example.freightaudit.audit.security;

import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 内部入口的身份校验：信封签名由 {@link EnvelopeVerifier} 验证，动作/角色由 identity 复核；
 * 复核结果绑定到线程并由 {@link TenantTransactions}/{@link TenantScope} 设置 RLS 上下文。
 */
@Component
public class TenantAccess {
    private final IdentityDirectory identity;
    public TenantAccess(IdentityDirectory identity){this.identity=identity;}

    /** 当前线程已复核身份；未绑定视为未认证，绝不回退到请求参数。 */
    public TenantContext current(){
        var bound=IdentityContext.current();
        if(bound==null||bound.space().isBlank()||bound.actor().isBlank())
            throw new AccessDeniedException("缺少已验证的租户上下文");
        return new TenantContext(bound.actor(),bound.space(),bound.organizationRole(),bound.platformRole());
    }

    /**
     * 复核并绑定：space/角色只来自复核响应，信封里的 space 与复核结果不一致即拒绝。
     * 每次用户动作调用一次，不缓存授权。
     */
    public TenantContext verify(VerifiedEnvelope envelope,String action){
        String kind="PERSONAL".equals(envelope.spaceKind())?"PERSONAL":"ORGANIZATION";
        var decision=identity.resolve(envelope.actor(),kind,envelope.spaceId(),
            "ORGANIZATION".equals(kind)?envelope.organizationRole():null,action);
        if(!envelope.spaceId().equals(decision.space()))throw AuditApiException.denied("账号或成员权限已撤销");
        if(!envelope.actor().equals(decision.actor()))throw AuditApiException.unauthenticated("身份复核结果与调用方不一致");
        return new TenantContext(decision.actor(),decision.space(),decision.organizationRole(),decision.platformRole());
    }

    /** 复算请求者角色复核：重跑/调整/重复复核沿用 04-B 冻结的角色政策。 */
    public void requireReconciliation(TenantContext context,String kind){
        String role=context.role();
        boolean allowed=Set.of("OWNER","ADMIN","LOGISTICS").contains(role)
            ||("BILL_CONFIRM".equals(kind)&&"MANAGER".equals(role))
            ||("DUPLICATE_REVIEW".equals(kind)&&"REVIEWER".equals(role));
        if(!allowed)throw new AccessDeniedException("复算请求者已无权执行该业务动作");
    }

    /** 后台任务按记录的上传账号重建上下文（恢复/补偿用）。 */
    public TenantContext worker(String space,String actor,String organizationRole){
        if(space==null||space.isBlank()||actor==null||actor.isBlank())
            throw new AccessDeniedException("后台任务缺少上传账号");
        var decision=identity.resolve(actor,organizationRole==null?"PERSONAL":"ORGANIZATION",
            organizationRole==null?null:space,organizationRole,"RECOVERY_READ");
        if(!space.equals(decision.space()))throw new AccessDeniedException("上传账号已停用或成员权限已撤销");
        return new TenantContext(decision.actor(),decision.space(),decision.organizationRole(),decision.platformRole());
    }
}
