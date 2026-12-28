package com.example.freightaudit.identity.directory;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.example.freightaudit.identity.Json;
import com.example.freightaudit.identity.authority.IdentityAuthority;
import com.example.freightaudit.identity.directory.mapper.IdentityDirectoryMapper;
import com.example.freightaudit.identity.security.EnvelopeVerifier;
import com.example.freightaudit.identity.security.IdentityApiException;
import com.example.freightaudit.identity.security.mapper.TenantContextMapper;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 身份目录唯一可写权威：认证委托、空间解析、注册、企业、邀请与成员。
 * 每个写操作在自己的事务内设置 audit.actor/audit.tenant、写目录行、写本地 audit_event 并维护撤权序号；
 * 密码只在本服务内做 BCrypt 校验/编码，响应不返回哈希。
 */
@Service
public class IdentityDirectory {
    private static final Set<String> MEMBER_ROLES=Set.of("LOGISTICS","REVIEWER","CASHIER","VIEWER");
    private final TransactionTemplate tx;
    private final IdentityAuthority authority;
    private final IdentityDirectoryMapper queries;
    private final TenantContextMapper context;
    private final BCryptPasswordEncoder encoder=new BCryptPasswordEncoder();

    public IdentityDirectory(TransactionTemplate tx,IdentityAuthority authority,
            IdentityDirectoryMapper queries,TenantContextMapper context){
        this.tx=tx;this.authority=authority;this.queries=queries;this.context=context;
    }

    /** 浏览器登录委托：只返回角色与空间，不返回密码哈希；失败返回 DENY 由宿主映射登录失败页。 */
    public Map<String,Object> authenticate(String actor,String password){
        var account=queries.login(actor);
        if(account==null)return deny("BAD_CREDENTIALS","用户名或密码错误");
        if(!Boolean.TRUE.equals(account.get("enabled")))return deny("ACCOUNT_DISABLED","账号已停用");
        String hash=String.valueOf(account.get("password_hash"));
        if(password==null||!encoder.matches(password,hash))return deny("BAD_CREDENTIALS","用户名或密码错误");
        var spaces=new ArrayList<Map<String,Object>>();
        var personalSpaces=queries.identitySpaces(actor,null,null);
        if(!personalSpaces.isEmpty()){
            Map<String,Object> personal=new LinkedHashMap<>();
            personal.put("kind","PERSONAL");personal.put("id",personalSpaces.getFirst());personal.put("role",null);
            spaces.add(personal);
        }
        var rows=inTx(actor,null,()->queries.memberships(actor));
        for(var row:rows){
            Map<String,Object> organization=new LinkedHashMap<>();
            organization.put("kind","ORGANIZATION");organization.put("id",row.get("space"));
            organization.put("role",row.get("role"));organization.put("name",row.get("name"));
            spaces.add(organization);
        }
        var response=new LinkedHashMap<String,Object>();
        response.put("schemaVersion","1.0");
        response.put("decision","ALLOW");response.put("reasonCode","");
        response.put("actor",actor);response.put("platformRole",account.get("role"));response.put("enabled",true);
        response.put("spaces",spaces);
        return response;
    }

    /**
     * 每请求/每事务重验：等价 audit_identity_space；无权限时 409 SPACE_MISMATCH，不跨空间回落。
     * 企业空间允许不带角色（null/空）表示“按当前成员角色”，便于宿主的每请求重验；
     * 带角色时必须是当前角色，否则视为角色已变化并拒绝（在途动作随之失败）。
     */
    public Map<String,Object> resolveSpace(String actor,String kind,String spaceId,String organizationRole){
        var account=queries.login(actor);
        if(account==null||!Boolean.TRUE.equals(account.get("enabled")))
            throw IdentityApiException.accountDisabled("账号不存在或已停用");
        boolean personal="PERSONAL".equals(kind);
        if(personal&&spaceId!=null&&!spaceId.isBlank()){
            var own=queries.identitySpaces(actor,null,null);
            if(own.isEmpty()||!own.getFirst().equals(spaceId))
                throw IdentityApiException.spaceMismatch("个人空间与当前账号不一致");
        }
        String role=personal?null:authority.memberRole(actor,spaceId);
        if(!personal){
            if(role==null)throw IdentityApiException.spaceMismatch("账号或工作空间权限已失效");
            if(organizationRole!=null&&!organizationRole.isBlank()&&!organizationRole.equals(role))
                throw IdentityApiException.spaceMismatch("成员角色已变化，请重新选择工作空间");
        }
        var rows=queries.identitySpaces(actor,personal?null:spaceId,personal?null:role);
        if(rows.size()!=1)throw IdentityApiException.spaceMismatch("账号或工作空间权限已失效");
        String resolved=rows.getFirst();
        String effectiveRole=personal?String.valueOf(account.get("role")):role;
        long epoch=authority.epoch(actor,"ACTIVE|"+(personal?"PERSONAL":"ORGANIZATION")+"|"+resolved+"|"+effectiveRole);
        var response=new LinkedHashMap<String,Object>();
        response.put("schemaVersion","1.0");response.put("decision","ALLOW");response.put("reasonCode","");
        response.put("actor",actor);
        response.put("space",Map.of("kind",personal?"PERSONAL":"ORGANIZATION","id",resolved));
        response.put("organizationRole",role);
        response.put("platformRole",account.get("role"));
        response.put("revocationEpoch",epoch);
        response.put("verifiedAt",DateTimeFormatter.ISO_INSTANT.format(Instant.now()));
        return response;
    }

    /** 企业列表；成员列表仅当前企业 MANAGER 可见（沿用原页面语义）。 */
    public Map<String,Object> spaces(String actor,String currentSpace){
        return inTx(actor,null,()->{
            var rows=queries.memberships(actor);
            List<Map<String,Object>> members=List.of();
            if(currentSpace!=null&&!currentSpace.isBlank()
                &&"MANAGER".equals(authority.memberRole(actor,currentSpace))){
                members=queries.members(currentSpace);
            }
            return Map.of("spaces",rows,"members",members,"current",currentSpace==null?"":currentSpace);
        });
    }

    /** 注册：保留原用户名/密码规则与个人空间 user:&lt;name&gt;；重复用户名不覆盖。 */
    public Map<String,Object> register(String actor,String username,String password){
        validateAccount(username,password);
        if(!actor.equals(username))throw IdentityApiException.validation("注册信封 actor 与新账号不一致");
        String digest=encoder.encode(password);
        Integer inserted=inTx(actor,"user:"+username,()->{
            Integer count=queries.registerAccount(username,digest);
            if(count!=null&&count==1)event(actor,"REGISTER",username,Map.of(),"user:"+username);
            return count;
        });
        if(inserted==null||inserted!=1)throw IdentityApiException.duplicate("该用户名已被使用，请更换用户名或直接登录");
        return Map.of("decision","ALLOW","actor",username,"space","user:"+username);
    }

    public Map<String,Object> createOrganization(String actor,String name){
        if(name==null||name.isBlank()||name.length()>80)throw IdentityApiException.validation("企业名称需为 1 到 80 个字符");
        String id="org:"+UUID.randomUUID();
        inTx(actor,id,()->{
            queries.insertOrganization(id,name.strip(),actor);
            queries.insertOrganizationManager(id,actor);
            event(actor,"CREATE_ORG",id,Map.of(),id);
            return null;
        });
        return Map.of("space",id);
    }

    /** 邀请：仅 MANAGER；被邀请人须已注册、可用、未加入；只返回一次明文码，库存 SHA-256 摘要。 */
    public Map<String,Object> invite(String actor,String space,String username,String role){
        if(role==null||!MEMBER_ROLES.contains(role))throw IdentityApiException.validation("角色无效");
        if(space==null||space.isBlank())throw IdentityApiException.validation("缺少企业空间");
        if(username==null||username.isBlank())throw IdentityApiException.validation("缺少受邀账号");
        String code=inTx(actor,space,()->{
            if(!"MANAGER".equals(authority.memberRole(actor,space)))
                throw IdentityApiException.denied("仅企业管理员可邀请成员");
            Boolean invitable=queries.accountInvitable(username,space);
            if(!Boolean.TRUE.equals(invitable))
                throw IdentityApiException.validation("请核实受邀账号已注册、可用且尚未加入");
            String value=UUID.randomUUID().toString();
            queries.insertInvitation(EnvelopeVerifier.sha256(value.getBytes(UTF_8)),space,username,role);
            event(actor,"INVITE",username,Map.of("role",role),space);
            return value;
        });
        return Map.of("code",code,"expiresInSeconds",86400);
    }

    /** 接受邀请：单次使用、过期拒绝；成功后成员关系与审计同事务，并递增该 actor 撤权序号。 */
    public Map<String,Object> acceptInvitation(String actor,String code){
        if(code==null||code.isBlank())throw IdentityApiException.validation("缺少邀请码");
        String space=inTx(actor,null,()->{
            String digest=EnvelopeVerifier.sha256(code.strip().getBytes(UTF_8));
            var found=queries.consumeInvitation(digest,actor);
            if(found.isEmpty())throw IdentityApiException.validation("邀请码无效、已使用、已过期或账号不匹配");
            String target=String.valueOf(found.getFirst().get("space"));
            String role=String.valueOf(found.getFirst().get("role"));
            context.bindTenant(target);
            int inserted=queries.insertMembershipIfAbsent(target,actor,role);
            if(inserted==0)throw IdentityApiException.validation("已经加入该企业");
            queries.expireInvitations(target,actor);
            event(actor,"JOIN_ORG",target,Map.of("role",role),target);
            authority.epoch(actor,"JOINED|"+target+"|"+role);
            return target;
        });
        return Map.of("space",space);
    }

    /** 移除成员：不得移除 MANAGER；撤销后对方下一次校验点拒绝，并递增其撤权序号。 */
    public Map<String,Object> removeMember(String actor,String space,String username){
        if(space==null||space.isBlank()||username==null||username.isBlank())
            throw IdentityApiException.validation("缺少企业或成员");
        inTx(actor,space,()->{
            if(!"MANAGER".equals(authority.memberRole(actor,space)))
                throw IdentityApiException.denied("仅企业管理员可移除成员");
            int removed=queries.deleteMember(space,username);
            if(removed!=1)throw IdentityApiException.validation("无法移除此成员（不存在或为企业管理员）");
            queries.expireInvitations(space,username);
            event(actor,"REMOVE_MEMBER",username,Map.of(),space);
            authority.epoch(username,"REMOVED|"+space);
            return null;
        });
        return Map.of("ok",true);
    }

    /** 平台用户列表：保持原 /admin 视图字段；非平台管理员 403。 */
    public Map<String,Object> users(String actor){
        var rows=inTx(actor,null,()->{
            requirePlatformAdmin(actor);
            return queries.appUsers();
        });
        return Map.of("users",rows);
    }

    /** 平台账号启停/角色：沿用原“不能跨空间授权”条件，不把平台管理员降级，不授予客户业务权限。 */
    public Map<String,Object> updateUser(String actor,String username,boolean enabled,String role){
        if(!Set.of("OWNER","VIEWER","REVIEWER").contains(role))throw IdentityApiException.validation("角色无效");
        inTx(actor,null,()->{
            requirePlatformAdmin(actor);
            var spaces=queries.userSpaces(username);
            if(spaces.isEmpty())throw IdentityApiException.validation("账号不存在");
            String targetSpace=spaces.getFirst();
            context.bindTenant(targetSpace);
            int updated=queries.updateUser(username,enabled,role);
            if(updated!=1)throw IdentityApiException.validation("不能跨空间授权");
            event(actor,"USER_CHANGED",username,Map.of("role",role,"enabled",enabled),targetSpace);
            authority.epoch(username,"USER_CHANGED|"+role+"|"+enabled);
            return null;
        });
        return Map.of("ok",true);
    }

    private void requirePlatformAdmin(String actor){
        Boolean admin=queries.platformAdmin(actor);
        if(!Boolean.TRUE.equals(admin))throw IdentityApiException.denied("仅平台管理员可执行该目录操作");
    }
    private void event(String actor,String action,String resource,Object detail,String space){
        queries.insertEvent(actor,action,resource,Json.write(detail),space);
    }
    private <T> T inTx(String actor,String tenant,Supplier<T> work){
        return tx.execute(status->{
            context.bindActor(actor);
            context.bindTenant(tenant==null?"":tenant);
            return work.get();
        });
    }
    private static void validateAccount(String username,String password){
        if(username==null||!username.matches("[a-zA-Z0-9_]{3,32}"))
            throw IdentityApiException.validation("用户名需为 3 至 32 个英文字母、数字或下划线");
        if(Set.of("admin","reviewer","viewer").contains(username.toLowerCase(Locale.ROOT)))
            throw IdentityApiException.validation("该用户名为系统保留名");
        if(password==null||password.isBlank()||password.codePointCount(0,password.length())<8)
            throw IdentityApiException.validation("密码至少需要 8 个字符，不能全为空格");
        if(password.getBytes(UTF_8).length>72)
            throw IdentityApiException.validation("密码过长，请缩短至 72 个字节以内");
    }
    private static Map<String,Object> deny(String reason,String message){
        var response=new LinkedHashMap<String,Object>();
        response.put("schemaVersion","1.0");response.put("decision","DENY");response.put("reasonCode",reason);
        response.put("message",message);
        return response;
    }
}
