package com.example.freightaudit.security;

import com.example.freightaudit.ingestion.AuditStore;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.bind.annotation.*;

/**
 * 企业/邀请/成员页面入口：目录写入全部委托 identity（唯一可写权威），宿主只保留本地动作审计。
 * 角色守卫先按当前会话判定，identity 侧再按当前目录状态复核。
 */
@org.springframework.stereotype.Service

public class OrganizationApplicationService {
    private final AuditStore store;
    private final IdentityDirectory identity;
    public OrganizationApplicationService(AuditStore store,IdentityDirectory identity){this.store=store;this.identity=identity;}

    public Map<String,Object> list(Principal user,HttpServletRequest req){
        return identity.spaces(user.getName(),store.space());
    }

    public Map<String,String> create(String name,Principal user){
        if(name==null||name.isBlank()||name.length()>80)throw new IllegalArgumentException("企业名称需为 1 到 80 个字符");
        var created=identity.createOrganization(user.getName(),name.strip(),UUID.randomUUID().toString());
        String id=String.valueOf(created.get("space"));
        store.event(user.getName(),"CREATE_ORG",id,Map.of());
        return Map.of("space",id);
    }

    public Map<String,Boolean> change(String space,Principal user,HttpServletRequest req){
        if(!space.isEmpty()&&!member(space,user.getName()))throw new org.springframework.security.access.AccessDeniedException("无权访问该企业");
        store.event(user.getName(),"SWITCH_SPACE",space,Map.of());
        var session=req.getSession();
        if(space.isEmpty())session.removeAttribute("organization");else session.setAttribute("organization",space);
        new HttpSessionCsrfTokenRepository().saveToken(null,req,null);
        return Map.of("ok",true);
    }

    @PreAuthorize("hasRole('MANAGER')")
    public Map<String,String> invite(String username,String role,Principal actor){
        if(!Set.of("LOGISTICS","REVIEWER","CASHIER","VIEWER").contains(role))throw new IllegalArgumentException("角色无效");
        String space=store.space();
        var invited=identity.invite(actor.getName(),space,username,role,UUID.randomUUID().toString());
        store.event(actor.getName(),"INVITE",username,Map.of("role",role));
        return Map.of("code",String.valueOf(invited.get("code")));
    }

    public Map<String,String> join(String code,Principal actor){
        var joined=identity.acceptInvitation(actor.getName(),code,UUID.randomUUID().toString());
        String space=String.valueOf(joined.get("space"));
        IdentityContext.with(space,actor.getName(),null,()->{
            store.event(actor.getName(),"JOIN_ORG",space,Map.of());return null;
        });
        return Map.of("space",space);
    }

    @PreAuthorize("hasRole('MANAGER')")
    public Map<String,Boolean> remove(String username,Principal actor){
        String space=store.space();
        identity.removeMember(actor.getName(),space,username,UUID.randomUUID().toString());
        store.event(actor.getName(),"REMOVE_MEMBER",username,Map.of());
        return Map.of("ok",true);
    }

    private boolean member(String space,String actor){
        Object rows=identity.spaces(actor,null).get("spaces");
        if(!(rows instanceof List<?> list))return false;
        return list.stream().anyMatch(row->row instanceof Map<?,?> map&&space.equals(map.get("space")));
    }
}
