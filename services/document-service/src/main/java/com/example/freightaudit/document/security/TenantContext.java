package com.example.freightaudit.document.security;

/** 只能由已验证的服务信封构造；不接受请求体、消息字段或自签对象作为身份依据。 */
public record TenantContext(String tenant,String actor,String organizationRole){
    public TenantContext{
        if(tenant==null||tenant.isBlank())throw new IllegalArgumentException("缺少已验证的空间");
        if(actor==null||actor.isBlank())throw new IllegalArgumentException("缺少已验证的账号");
    }
    public boolean organization(){return organizationRole!=null;}
}
