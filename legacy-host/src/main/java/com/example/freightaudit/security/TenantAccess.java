package com.example.freightaudit.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

@Service
public class TenantAccess {
    private final JdbcTemplate jdbc;
    public TenantAccess(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public TenantContext current() {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if(auth==null||!auth.isAuthenticated()||auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)
            throw new AccessDeniedException("请先登录并选择工作空间");
        var organization=auth.getDetails() instanceof SecurityConfiguration.Organization o?o:null;
        var rows=jdbc.queryForList("select space from audit_identity_space(?,?,?)",String.class,auth.getName(),
            organization==null?null:organization.space(),organization==null?null:organization.role());
        if(rows.size()!=1)throw new AccessDeniedException("账号或工作空间权限已失效");
        return new TenantContext(rows.getFirst(),auth.getName(),organization==null?null:organization.role());
    }
    public void revalidate(TenantContext context) {
        if(context==null)throw new AccessDeniedException("缺少已验证的租户上下文");
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if(auth!=null&&auth.isAuthenticated()&&!auth.getName().equals(context.actor()))throw new AccessDeniedException("租户上下文与当前身份不符");
        var rows=jdbc.queryForList("select space from audit_identity_space(?,?,?)",String.class,context.actor(),context.organization()?context.tenant():null,context.organizationRole());
        if(rows.size()!=1||!context.tenant().equals(rows.getFirst()))throw new AccessDeniedException("账号或成员权限已撤销");
    }
    /** Recheck the exact action that created this calculation request. */
    public void requireReconciliation(TenantContext context,String kind){
        revalidate(context);
        String role=context.organization()?context.organizationRole():jdbc.queryForObject(
            "select role from audit_login(?) where enabled",String.class,context.actor());
        boolean allowed=java.util.Set.of("OWNER","ADMIN","LOGISTICS").contains(role)
            ||("BILL_CONFIRM".equals(kind)&&"MANAGER".equals(role))
            ||("DUPLICATE_REVIEW".equals(kind)&&"REVIEWER".equals(role));
        if(!allowed)throw new AccessDeniedException("复算请求者已无权执行该业务动作");
    }
    /** Rebuilds a tenant context for a queued background task from its recorded uploader identity. */
    public TenantContext worker(String space,String actor,String organizationRole){
        if(space==null||space.isBlank()||actor==null||actor.isBlank())throw new AccessDeniedException("后台任务缺少上传账号");
        var rows=jdbc.queryForList("select space from audit_identity_space(?,?,?)",String.class,actor,
            organizationRole==null?null:space,organizationRole);
        if(rows.size()!=1||!space.equals(rows.getFirst()))throw new AccessDeniedException("上传账号已停用或成员权限已撤销");
        return new TenantContext(space,actor,organizationRole);
    }
}
