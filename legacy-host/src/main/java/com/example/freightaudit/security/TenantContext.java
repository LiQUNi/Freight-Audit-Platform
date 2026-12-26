package com.example.freightaudit.security;

/** Constructed only by the verified identity directory, never from request JSON. */
public final class TenantContext {
    private final String tenant,actor,organizationRole,platformRole;
    TenantContext(String tenant,String actor,String organizationRole){this(tenant,actor,organizationRole,null);}
    TenantContext(String tenant,String actor,String organizationRole,String platformRole){
        this.tenant=tenant;this.actor=actor;this.organizationRole=organizationRole;this.platformRole=platformRole;
    }
    public String tenant(){return tenant;}
    public String actor(){return actor;}
    public String organizationRole(){return organizationRole;}
    /** 个人空间的平台角色（ADMIN/REVIEWER/VIEWER/OWNER），由 identity 复核结果携带；企业空间为空。 */
    public String platformRole(){return platformRole;}
    public boolean organization(){return organizationRole!=null;}
}
