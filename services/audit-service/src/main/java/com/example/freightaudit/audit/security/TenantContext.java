package com.example.freightaudit.audit.security;

/**
 * 请求内已验证租户上下文；只由签名信封 + identity 复核结果构造，不接受请求参数或消息字段。
 * organizationRole 只为企业空间；platformRole 只为个人空间。
 */
public record TenantContext(String actor,String space,String organizationRole,String platformRole) {
    /** 仅携带企业角色的兼容构造（FIN 准入协议）：个人空间由此构造时平台角色为空。 */
    public TenantContext(String actor,String space,String role){this(actor,space,role,role);}
    public String tenant(){return space;}
    public boolean organization(){return organizationRole!=null;}
    /** 生效角色：企业空间取成员角色，个人空间取平台角色。 */
    public String role(){return organizationRole!=null?organizationRole:platformRole;}
}
