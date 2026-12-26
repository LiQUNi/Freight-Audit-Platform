package com.example.freightaudit.ingestion;

import static com.example.freightaudit.Json.*;
import com.example.freightaudit.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Repository;

/** Workspace projections and settings require a verified tenant on every entry. */
@Repository
public class WorkspaceRepository {
    private final JdbcTemplate jdbc;
    private final TenantTransactions transactions;
    private final com.example.freightaudit.document.RemoteDocumentClient remote;
    private final com.example.freightaudit.document.RemoteReplies replies;
    private final boolean remoteEnabled;
    public WorkspaceRepository(JdbcTemplate jdbc,TenantTransactions transactions,
            com.example.freightaudit.document.RemoteDocumentClient remote,
            com.example.freightaudit.document.RemoteReplies replies,
            @org.springframework.beans.factory.annotation.Value("${audit.document.remote-enabled:false}") boolean remoteEnabled){
        this.jdbc=jdbc;this.transactions=transactions;this.remote=remote;this.replies=replies;this.remoteEnabled=remoteEnabled;
    }

    private String role(TenantContext tenant){
        return tenant.organization()?tenant.organizationRole():jdbc.queryForObject("select role from app_user where username=? and enabled",String.class,tenant.actor());
    }
    private void requireRole(TenantContext tenant,String... allowed){
        if(!Set.of(allowed).contains(role(tenant)))throw new AccessDeniedException("当前工作空间角色无此权限");
    }
    private List<Map<String,Object>> datasets(TenantContext tenant){
        return jdbc.queryForList("select id,name,kind,sha256,created_at,scheduled from dataset where space=? and kind in ('UPS','PARCEL') order by created_at desc",tenant.tenant());
    }
    public List<Map<String,Object>> home(TenantContext tenant,UUID run,boolean allowUnpublished){
        return transactions.readSnapshot(tenant,()->{
            if(run!=null){
                String status=jdbc.queryForObject("select status from audit_run where space=? and id=?",String.class,tenant.tenant(),run);
                if(!allowUnpublished&&!"COMPLETED".equals(status))throw new IllegalStateException("批次尚未发布");
            }
            return datasets(tenant);
        });
    }
    public Map<String,Object> snapshot(TenantContext tenant,UUID dataset){
        var result=transactions.readSnapshot(tenant,()->{
            String role=role(tenant),space=tenant.tenant();
            var out=new LinkedHashMap<String,Object>();
            out.put("publish",Set.of("MANAGER","ADMIN","OWNER").contains(role));
            out.put("reviewContract",Set.of("MANAGER","ADMIN","OWNER","REVIEWER").contains(role));
            out.put("space",space);
            out.put("spaceName",tenant.organization()?jdbc.queryForObject("select name from organization where space=?",String.class,space):space.equals("team")?"内部团队":"个人空间");
            out.put("username",tenant.actor());out.put("admin",role.equals("ADMIN"));
            out.put("manage",Set.of("LOGISTICS","ADMIN","OWNER").contains(role));
            out.put("cashier",Set.of("CASHIER","OWNER","ADMIN").contains(role));
            out.put("approve",!Set.of("LOGISTICS","VIEWER").contains(role));out.put("write",!role.equals("VIEWER"));
            out.put("datasets",datasets(tenant));
            out.put("runs",jdbc.queryForList("select r.id,r.dataset_id,r.status,r.completed_count,r.created_at,r.error,d.name,d.kind from audit_run r join dataset d on d.space=r.space and d.id=r.dataset_id where r.space=? and d.kind in ('UPS','PARCEL') order by r.created_at desc",space));
            out.put("cases",jdbc.queryForList("select id,run_id,tracking_id,status,updated_at,version,draft is not null as drafted from dispute_case where space=? order by updated_at desc",space));
            out.put("carriers",jdbc.queryForList("select code,name from carrier where space=? order by code",space));
            if(dataset!=null)out.put("data",MAPPER.convertValue(parse(jdbc.queryForObject("select body::text from dataset where space=? and id=?",String.class,space,dataset)),Map.class));
            if(!role.equals("VIEWER"))out.put("extractions",jdbc.queryForList("select id,filename,status,created_at from extraction where space=? order by created_at desc",space));
            if(role.equals("ADMIN")){
                out.put("users",jdbc.queryForList("select username,role,enabled from app_user order by username"));
                out.put("events",jdbc.queryForList("select actor,action,created_at,resource_id from audit_event where space=? order by id desc limit 100",space));
            }
            return out;
        });
        // 远程模式：提取历史由 document 提供；document 故障只影响该列表，不拖垮工作台其他查询。
        if(remoteEnabled&&!role(tenant).equals("VIEWER")){
            try{result.put("extractions",replies.list(remote.extractions(tenant,10)));}
            catch(RuntimeException unavailable){result.put("extractions",List.of());result.put("extractionsUnavailable",true);}
        }
        return result;
    }
    public void user(TenantContext tenant,String username,boolean enabled,String role){
        transactions.write(tenant,()->{
            requireRole(tenant,"ADMIN");
            if(!Set.of("OWNER","VIEWER","REVIEWER").contains(role))throw new IllegalArgumentException("角色无效");
            if(jdbc.update("update app_user set enabled=?,role=? where username=? and role<>'ADMIN' and ((space='team' and ?<>'OWNER') or (space<>'team' and ?='OWNER'))",enabled,role,username,role,role)!=1)
                throw new IllegalArgumentException("不能跨空间授权");
            event(tenant,"USER_CHANGED",username,Map.of("role",role,"enabled",enabled));return null;
        });
    }
    public void schedule(TenantContext tenant,UUID dataset,boolean enabled){
        transactions.write(tenant,()->{
            requireRole(tenant,"ADMIN","OWNER","LOGISTICS");
            if(jdbc.update("update dataset set scheduled=? where id=? and space=?",enabled,dataset,tenant.tenant())!=1)
                throw new org.springframework.dao.EmptyResultDataAccessException(1);
            event(tenant,"SCHEDULE_CHANGED",dataset.toString(),Map.of("enabled",enabled));return null;
        });
    }
    public void carrier(TenantContext tenant,String code,String name){
        transactions.write(tenant,()->{
            requireRole(tenant,"ADMIN","OWNER","LOGISTICS");
            jdbc.update("insert into carrier(space,code,name) values(?,?,?) on conflict(space,code) do update set name=excluded.name",tenant.tenant(),code,name);
            event(tenant,"CARRIER_SAVED",code,Map.of("name",name));return null;
        });
    }
    private void event(TenantContext tenant,String action,String id,Object detail){
        jdbc.update("insert into audit_event(actor,action,resource_id,detail,space) values(?,?,?,?::jsonb,?)",tenant.actor(),action,id,write(detail),tenant.tenant());
    }
}
