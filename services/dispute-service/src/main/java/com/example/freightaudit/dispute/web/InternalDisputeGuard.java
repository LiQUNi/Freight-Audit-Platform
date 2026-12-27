package com.example.freightaudit.dispute.web;

import com.example.freightaudit.dispute.security.DisputeApiException;
import com.example.freightaudit.dispute.security.EnvelopeVerifier;
import com.example.freightaudit.dispute.security.IdentityContext;
import com.example.freightaudit.dispute.security.TenantAccess;
import com.example.freightaudit.dispute.security.TenantContext;
import com.example.freightaudit.dispute.security.VerifiedEnvelope;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 内部入口统一守卫：信封签名（调用方/动作/有效期）→ 请求摘要 → identity 动作复核 → 线程绑定。
 * 任一步失败都关闭请求，不回退到信封内的角色。
 */
@Component
public class InternalDisputeGuard {
    private final EnvelopeVerifier verifier;
    private final TenantAccess access;
    public InternalDisputeGuard(EnvelopeVerifier verifier,TenantAccess access){this.verifier=verifier;this.access=access;}

    public TenantContext verify(String envelope,String signature,String action,String body,String identityAction){
        var verified=verifier.verify(envelope,signature,action);
        requireDigest(verified,EnvelopeVerifier.sha256((body==null?"":body).getBytes(StandardCharsets.UTF_8)));
        return access.verify(verified,identityAction);
    }
    /** GET 的摘要覆盖 “GET 路径（不含查询串）”，与调用方一致；查询串不是授权依据。 */
    public TenantContext verifyGet(String envelope,String signature,String action,String path,String identityAction){
        var verified=verifier.verify(envelope,signature,action);
        requireDigest(verified,EnvelopeVerifier.requestDigest("GET",path));
        return access.verify(verified,identityAction);
    }

    public <T> T scoped(TenantContext tenant,Supplier<T> work){
        var scope=IdentityContext.open(new IdentityContext.Identity(
            tenant.space(),tenant.actor(),tenant.organizationRole(),tenant.platformRole()));
        try{return work.get();}finally{scope.close();}
    }

    private static void requireDigest(VerifiedEnvelope verified,String digest){
        if(!verified.requestDigest().equals(digest))
            throw DisputeApiException.unauthenticated("请求摘要与载荷不一致");
    }
}
