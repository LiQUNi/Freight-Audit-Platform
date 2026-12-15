package com.example.freightaudit.security;

import com.example.freightaudit.ingestion.AuditStore;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import com.example.freightaudit.web.*;


@org.springframework.stereotype.Service


public class OrganizationApplicationService {
    private final AuditStore store;
    private final JdbcTemplate db;
    public OrganizationApplicationService(AuditStore store){this.store=store;db=store.jdbc();}
    private static String hash(String code){return AuditStore.hash(code.strip().getBytes(StandardCharsets.UTF_8));}

    
    public Map<String,Object> list(Principal user,HttpServletRequest req){
        var spaces=db.queryForList("""
            select o.name,m.role,m.space from membership m join organization o using(space)
            where m.username=? order by o.created_at
            """,user.getName());
        var members=req.isUserInRole("MANAGER")?db.queryForList(
            "select username,role from membership where space=? order by username",store.space()):List.of();
        return Map.of("spaces",spaces,"members",members,"current",store.space());
    }
     @Transactional
    public Map<String,String> create( String name,Principal user){
        if(name.isBlank()||name.length()>80)throw new IllegalArgumentException("企业名称需为 1 到 80 个字符");
        String id="org:"+UUID.randomUUID();
        db.update("insert into organization(space,name,created_by) values(?,?,?)",id,name.strip(),user.getName());
        db.update("insert into membership values(?,?,'MANAGER')",id,user.getName());
        store.event(user.getName(),"CREATE_ORG",id,Map.of());
        return Map.of("space",id);
    }
    
    public Map<String,Boolean> change( String space,Principal user,HttpServletRequest req){
        if(!space.isEmpty()&&db.queryForList("select 1 from membership where space=? and username=?",space,user.getName()).isEmpty())
            throw new org.springframework.security.access.AccessDeniedException("无权访问该企业");
        store.event(user.getName(),"SWITCH_SPACE",space,Map.of());
        var session=req.getSession();
        if(space.isEmpty())session.removeAttribute("organization");else session.setAttribute("organization",space);
        new HttpSessionCsrfTokenRepository().saveToken(null,req,null);
        return Map.of("ok",true);
    }
     @Transactional @PreAuthorize("hasRole('MANAGER')")
    public Map<String,String> invite( String username, String role,Principal actor){
        if(!Set.of("LOGISTICS","REVIEWER","CASHIER","VIEWER").contains(role))throw new IllegalArgumentException("角色无效");
        String space=store.space();
        if(!Boolean.TRUE.equals(db.queryForObject("select audit_account_invitable(?,?)",Boolean.class,username,space)))
            throw new IllegalArgumentException("请核实受邀账号已注册、可用且尚未加入");
        String code=UUID.randomUUID().toString();
        db.update("insert into invitation values(?,?,?,?,now()+interval '24 hours',null)",hash(code),space,username,role);
        store.event(actor.getName(),"INVITE",username,Map.of("role",role));
        return Map.of("code",code);
    }
     @Transactional
    public Map<String,String> join( String code,Principal actor){
        var found=db.queryForList("""
            update invitation set used_at=now() where digest=? and recipient=? and expires_at>now()
            and used_at is null returning space,role
            """,hash(code),actor.getName());
        if(found.isEmpty())throw new IllegalArgumentException("邀请码无效、已使用、已过期或账号不匹配");
        String space=found.getFirst().get("space").toString();
        if(db.update("insert into membership values(?,?,?) on conflict do nothing",space,actor.getName(),found.getFirst().get("role"))==0)
            throw new IllegalArgumentException("已经加入该企业");
        db.update("update invitation set used_at=now() where space=? and recipient=? and used_at is null",space,actor.getName());
        db.queryForObject("select set_config('audit.tenant',?,true)",String.class,space);
        db.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,'JOIN_ORG',?,'{}',?)",actor.getName(),space,space);
        return Map.of("space",space);
    }
     @Transactional @PreAuthorize("hasRole('MANAGER')")
    public Map<String,Boolean> remove( String username,Principal actor){
        String space=store.space();
        if(db.update("delete from membership where space=? and username=? and role<>'MANAGER'",space,username)!=1)
            throw new IllegalArgumentException("无法移除此成员");
        db.update("update invitation set used_at=now() where space=? and recipient=? and used_at is null",space,username);
        store.event(actor.getName(),"REMOVE_MEMBER",username,Map.of());
        return Map.of("ok",true);
    }
}
