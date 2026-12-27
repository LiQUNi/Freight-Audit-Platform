package com.example.freightaudit.dispute.security;

/**
 * 内部入口的身份校验：信封签名由 {@link EnvelopeVerifier} 验证，动作/角色由 identity 复核；
 * 复核结果绑定到线程并由 {@link TenantTransactions}/{@link TenantScope} 设置 RLS 上下文。
 */
@org.springframework.stereotype.Component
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
        if(!envelope.spaceId().equals(decision.space()))throw DisputeApiException.denied("账号或成员权限已撤销");
        if(!envelope.actor().equals(decision.actor()))throw DisputeApiException.unauthenticated("身份复核结果与调用方不一致");
        return new TenantContext(decision.actor(),decision.space(),decision.organizationRole(),decision.platformRole());
    }
}
