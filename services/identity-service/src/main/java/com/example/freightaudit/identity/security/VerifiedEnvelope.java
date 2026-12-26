package com.example.freightaudit.identity.security;

import java.time.Instant;

/** 已校验签名的服务信封；actor/space 只来自签名内容，不接受请求头或消息字段。 */
public record VerifiedEnvelope(String operationId,String callerService,String actor,String spaceKind,String spaceId,
        String organizationRole,String action,String requestDigest,Instant issuedAt,Instant expiresAt,String nonce,
        String signature) {
    public boolean personal(){return "PERSONAL".equals(spaceKind);}
}
