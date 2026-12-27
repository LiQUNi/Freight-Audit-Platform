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
    private final IdentityDirectory identity;
    private final boolean remoteEnabled;
    private final com.example.freightaudit.dispute.DisputeRemote disputeRemote;
    public WorkspaceRepository(JdbcTemplate jdbc,TenantTransactions transactions,
            com.example.freightaudit.document.RemoteDocumentClient remote,
            com.example.freightaudit.document.RemoteReplies replies,
            @org.springframework.beans.factory.annotation.Value("${audit.document.remote-enabled:false}") boolean remoteEnabled,
            IdentityDirectory identity,com.example.freightaudit.dispute.DisputeRemote disputeRemote){
        this.jdbc=jdbc;this.transactions=transactions;this.remote=remote;this.replies=replies;this.remoteEnabled=remoteEnabled;
        this.identity=identity;this.disputeRemote=disputeRemote;
    }

    /** 角色只取自已复核的租户上下文（企业成员角色或平台角色），不再查询身份表。 */
    private String role(TenantContext tenant){
        String role=tenant.organization()?tenant.organizationRole():tenant.platformRole();
        if(role==null)throw new AccessDeniedException("当前工作空间角色未通过 identity 复核");
        return role;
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
        if(tenant==null)throw new AccessDeniedException("缺少租户上下文");
        // 企业名称由 identity 目录提供（跨域读取 2-D 口径：一次请求内单次读取，失败只影响该字段）。
        String spaceName=tenant.organization()?organizationName(tenant):tenant.tenant().equals("team")?"内部团队":"个人空间";
        var result=transactions.readSnapshot(tenant,()->{
            String role=role(tenant),space=tenant.tenant();
            var out=new LinkedHashMap<String,Object>();
            out.put("publish",Set.of("MANAGER","ADMIN","OWNER").contains(role));
            out.put("reviewContract",Set.of("MANAGER","ADMIN","OWNER","REVIEWER").contains(role));
            out.put("space",space);
            out.put("spaceName",spaceName);
            out.put("username",tenant.actor());out.put("admin",role.equals("ADMIN"));
            out.put("manage",Set.of("LOGISTICS","ADMIN","OWNER").contains(role));
            out.put("cashier",Set.of("CASHIER","OWNER","ADMIN").contains(role));
            out.put("approve",!Set.of("LOGISTICS","VIEWER").contains(role));out.put("write",!role.equals("VIEWER"));
            out.put("datasets",datasets(tenant));
            out.put("runs",jdbc.queryForList("select r.id,r.dataset_id,r.status,r.completed_count,r.created_at,r.error,d.name,d.kind from audit_run r join dataset d on d.space=r.space and d.id=r.dataset_id where r.space=? and d.kind in ('UPS','PARCEL') order by r.created_at desc",space));
            out.put("cases",List.of());
            out.put("carriers",jdbc.queryForList("select code,name from carrier where space=? order by code",space));
            if(dataset!=null)out.put("data",MAPPER.convertValue(parse(jdbc.queryForObject("select body::text from dataset where space=? and id=?",String.class,space,dataset)),Map.class));
            if(!role.equals("VIEWER"))out.put("extractions",jdbc.queryForList("select id,filename,status,created_at from extraction where space=? order by created_at desc",space));
            if(role.equals("ADMIN")){
                out.put("events",jdbc.queryForList("select actor,action,created_at,resource_id from audit_event where space=? order by id desc limit 100",space));
            }
            return out;
        });
        // 案件列表来自 dispute（每请求只读一次）；dispute 故障只影响该字段并标记，不返回陈旧金额。
        if(disputeRemote!=null&&disputeRemote.enabled()){
            try{result.put("cases",disputeRemote.cases());}
            catch(RuntimeException unavailable){result.put("cases",List.of());result.put("casesUnavailable",true);}
        }else{
            result.put("cases",transactions.read(tenant,()->jdbc.queryForList("""
                select id,run_id,tracking_id,status,updated_at,version,draft is not null as drafted
                from dispute_case where space=? order by updated_at desc
                """,tenant.tenant())));
        }
        // 平台用户列表由 identity 目录提供；身份服务故障只影响该列表，不拖垮工作台其他查询。
        if(role(tenant).equals("ADMIN")){
            try{result.put("users",identity.users(tenant.actor()));}
            catch(RuntimeException unavailable){result.put("users",List.of());result.put("usersUnavailable",true);}
        }
        // 远程模式：提取历史由 document 提供；document 故障只影响该列表，不拖垮工作台其他查询。
        if(remoteEnabled&&!role(tenant).equals("VIEWER")){
            try{result.put("extractions",replies.list(remote.extractions(tenant,10)));}
            catch(RuntimeException unavailable){result.put("extractions",List.of());result.put("extractionsUnavailable",true);}
        }
        return result;
    }
    /** 企业名称只经 identity 目录读取；目录不可用时退回空间标识，不阻塞工作台。 */
    private String organizationName(TenantContext tenant){
        try{
            Object rows=identity.spaces(tenant.actor(),null).get("spaces");
            if(rows instanceof List<?> list)for(Object row:list)
                if(row instanceof Map<?,?> map&&tenant.tenant().equals(map.get("space"))&&map.get("name")!=null)
                    return String.valueOf(map.get("name"));
        }catch(RuntimeException unavailable){
            // 身份服务故障只影响展示名
        }
        return tenant.tenant();
    }
    /** 平台账号启停/角色由 identity 目录执行；宿主先完成本地授权与动作审计，再调用 identity（不持连接做外部调用）。 */
    public void user(TenantContext tenant,String username,boolean enabled,String role){
        transactions.write(tenant,()->{
            requireRole(tenant,"ADMIN");
            if(!Set.of("OWNER","VIEWER","REVIEWER").contains(role))throw new IllegalArgumentException("角色无效");
            event(tenant,"USER_CHANGED",username,Map.of("role",role,"enabled",enabled));
            return null;
        });
        try{identity.updateUser(tenant.actor(),username,enabled,role,UUID.randomUUID().toString());}
        catch(IdentityDeniedException denied){throw new IllegalArgumentException(denied.getMessage());}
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
