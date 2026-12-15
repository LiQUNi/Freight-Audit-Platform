package com.example.freightaudit.security;

/** Constructed only by the verified identity directory, never from request JSON. */
public final class TenantContext {
    private final String tenant,actor,organizationRole;
    TenantContext(String tenant,String actor,String organizationRole){this.tenant=tenant;this.actor=actor;this.organizationRole=organizationRole;}
    public String tenant(){return tenant;}
    public String actor(){return actor;}
    public String organizationRole(){return organizationRole;}
    public boolean organization(){return organizationRole!=null;}
}
