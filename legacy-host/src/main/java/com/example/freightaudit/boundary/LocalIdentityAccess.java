package com.example.freightaudit.boundary;

import com.example.freightaudit.security.TenantAccess;
import com.example.freightaudit.security.TenantContext;
import org.springframework.stereotype.Component;

/** V3-01 同进程适配：身份仍由现单体的 authority（TenantAccess）验证，端口不新增信任来源。 */
@Component
public class LocalIdentityAccess implements IdentityAccess {
    private final TenantAccess access;
    public LocalIdentityAccess(TenantAccess access){this.access=access;}

    @Override public TenantContext current(){return access.current();}
    @Override public TenantContext backgroundActor(String space,String actor,String organizationRole){
        return access.worker(space,actor,organizationRole);
    }
}
