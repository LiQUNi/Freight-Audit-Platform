package com.example.freightaudit.audit.web;

import com.example.freightaudit.audit.security.AuditApiException;
import com.example.freightaudit.audit.security.EnvelopeVerifier;
import com.example.freightaudit.audit.security.IdentityContext;
import com.example.freightaudit.audit.security.TenantAccess;
import com.example.freightaudit.audit.security.TenantContext;
import com.example.freightaudit.audit.security.VerifiedEnvelope;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 内部入口统一守卫：信封签名（调用方/动作/有效期）→ 请求摘要 → identity 动作复核 → 线程绑定。
 * 三个步骤任一失败都关闭请求，不回退到信封内的角色。
 */
@Component
public class InternalAuditGuard {
    private final EnvelopeVerifier verifier;
    private final TenantAccess access;
    public InternalAuditGuard(EnvelopeVerifier verifier,TenantAccess access){this.verifier=verifier;this.access=access;}

    public TenantContext verify(String envelope,String signature,String action,String body,String identityAction){
        var verified=verifier.verify(envelope,signature,action);
        requireDigest(verified,EnvelopeVerifier.sha256((body==null?"":body).getBytes(StandardCharsets.UTF_8)));
        return access.verify(verified,identityAction);
    }
    /** GET 的摘要按 “GET 路径” 计算，与调用方一致；不把查询串当作授权依据。 */
    public TenantContext verifyGet(String envelope,String signature,String action,String path,String identityAction){
        var verified=verifier.verify(envelope,signature,action);
        requireDigest(verified,EnvelopeVerifier.requestDigest("GET",path));
        return access.verify(verified,identityAction);
    }

    /** multipart/二进制载荷：摘要覆盖规范串（字段与各件内容哈希），调用方与 audit 用同一算法。 */
    public TenantContext verifyDigest(String envelope,String signature,String action,String canonical,String identityAction){
        var verified=verifier.verify(envelope,signature,action);
        requireDigest(verified,EnvelopeVerifier.sha256(canonical.getBytes(StandardCharsets.UTF_8)));
        return access.verify(verified,identityAction);
    }
    /** 已由调用方算好摘要（例如原件字节 SHA-256）时直接比较。 */
    public TenantContext verifySha256(String envelope,String signature,String action,String sha256,String identityAction){
        var verified=verifier.verify(envelope,signature,action);
        requireDigest(verified,sha256);
        return access.verify(verified,identityAction);
    }

    public <T> T scoped(TenantContext tenant,Supplier<T> work){
        var scope=IdentityContext.open(new IdentityContext.Identity(
            tenant.space(),tenant.actor(),tenant.organizationRole(),tenant.platformRole()));
        try{return work.get();}finally{scope.close();}
    }

    private static void requireDigest(VerifiedEnvelope verified,String digest){
        if(!verified.requestDigest().equals(digest))
            throw AuditApiException.unauthenticated("请求摘要与载荷不一致");
    }
}
