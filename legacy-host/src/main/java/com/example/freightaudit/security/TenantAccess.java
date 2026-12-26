package com.example.freightaudit.security;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

/**
 * 每个入口/事务的身份校验：全部委托 identity 服务的 space/resolve（原 audit_identity_space 语义），
 * 宿主不再查询身份表；identity 不可达时抛 {@link IdentityUnavailableException}（调用方关闭，不降级放行）。
 */
@Service
public class TenantAccess {
    private final IdentityDirectory identity;
    public TenantAccess(IdentityDirectory identity){this.identity=identity;}

    public TenantContext current() {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if(auth==null||!auth.isAuthenticated()||auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)
            throw new AccessDeniedException("请先登录并选择工作空间");
        var organization=auth.getDetails() instanceof SecurityConfiguration.Organization o?o:null;
        var resolved=resolve(auth.getName(),organization);
        return new TenantContext(resolved.space(),auth.getName(),resolved.organizationRole(),resolved.platformRole());
    }
    public IdentityDirectory.Resolved revalidate(TenantContext context) {
        if(context==null)throw new AccessDeniedException("缺少已验证的租户上下文");
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if(auth!=null&&auth.isAuthenticated()&&!auth.getName().equals(context.actor()))throw new AccessDeniedException("租户上下文与当前身份不符");
        IdentityDirectory.Resolved resolved;
        try{
            resolved=identity.resolve(context.actor(),context.organization()?"ORGANIZATION":"PERSONAL",
                context.organization()?context.tenant():null,context.organizationRole());
        }catch(IdentityDeniedException denied){
            throw new AccessDeniedException(denied.getMessage());
        }
        if(!context.tenant().equals(resolved.space()))throw new AccessDeniedException("账号或成员权限已撤销");
        return resolved;
    }
    /** Recheck the exact action that created this calculation request. */
    public void requireReconciliation(TenantContext context,String kind){
        var resolved=revalidate(context);
        String role=context.organization()?resolved.organizationRole():resolved.platformRole();
        boolean allowed=java.util.Set.of("OWNER","ADMIN","LOGISTICS").contains(role)
            ||("BILL_CONFIRM".equals(kind)&&"MANAGER".equals(role))
            ||("DUPLICATE_REVIEW".equals(kind)&&"REVIEWER".equals(role));
        if(!allowed)throw new AccessDeniedException("复算请求者已无权执行该业务动作");
    }
    /** Rebuilds a tenant context for a queued background task from its recorded uploader identity. */
    public TenantContext worker(String space,String actor,String organizationRole){
        if(space==null||space.isBlank()||actor==null||actor.isBlank())throw new AccessDeniedException("后台任务缺少上传账号");
        IdentityDirectory.Resolved resolved;
        try{
            resolved=identity.resolve(actor,organizationRole==null?"PERSONAL":"ORGANIZATION",
                organizationRole==null?null:space,organizationRole);
        }catch(IdentityDeniedException denied){
            throw new AccessDeniedException(denied.getMessage());
        }
        if(!space.equals(resolved.space()))throw new AccessDeniedException("上传账号已停用或成员权限已撤销");
        return new TenantContext(space,actor,organizationRole,resolved.platformRole());
    }
    private IdentityDirectory.Resolved resolve(String actor,SecurityConfiguration.Organization organization){
        boolean personal=organization==null||organization.role()==null;
        try{
            return identity.resolve(actor,personal?"PERSONAL":"ORGANIZATION",
                personal?(organization==null?null:organization.space()):organization.space(),
                personal?null:organization.role());
        }catch(IdentityDeniedException denied){
            throw new AccessDeniedException(denied.getMessage());
        }
    }
}
