package com.example.freightaudit.audit.security;

/** 请求内已验证租户上下文；只由签名信封构造，不接受请求参数或消息字段。 */
public record TenantContext(String actor,String space,String role) {}
