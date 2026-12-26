package com.example.freightaudit.support;

import com.example.freightaudit.security.IdentityDeniedException;
import com.example.freightaudit.security.IdentityDirectory;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 测试作用域身份适配（仅 src/test）：按 identity 契约的端点语义读宿主测试库的同一套身份表与 SECURITY DEFINER 函数，
 * 让既有单进程测试在没有 identity 进程时保持原断言。生产实现只有 {@code HttpIdentityDirectory}，此处不进入构建产物。
 * 目录读用未绑定连接（SECURITY DEFINER 函数不受 RLS 限制），写操作在解析出的 space 绑定下执行，等价原单体内行为。
 */
@Component
@ConditionalOnProperty(name="audit.identity.mode",havingValue="embedded")
public class EmbeddedIdentityDirectory implements IdentityDirectory {
    private static final Set<String> MEMBER_ROLES=Set.of("LOGISTICS","REVIEWER","CASHIER","VIEWER");
    private final JdbcTemplate jdbc;
    private final JdbcTemplate reads;
    private final org.springframework.transaction.support.TransactionTemplate readTx;
    private final BCryptPasswordEncoder encoder=new BCryptPasswordEncoder();

    public EmbeddedIdentityDirectory(JdbcTemplate jdbc){
        this.jdbc=jdbc;
        var raw=new RawDataSource(jdbc.getDataSource());
        this.reads=new JdbcTemplate(raw);
        this.readTx=new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(raw));
    }
    /** 非 Spring 的单进程测试用工厂（真实 DB 断言，不是 mock）。 */
    public static EmbeddedIdentityDirectory of(JdbcTemplate jdbc){return new EmbeddedIdentityDirectory(jdbc);}

    /** 目录读以 actor 身份、短事务内执行：等价 identity 服务的 inTx(actor, ...)，满足 V10 的行级策略。 */
    private <T> T readAs(String actor,java.util.function.Supplier<T> work){
        return readTx.execute(status->{
            reads.queryForObject("select set_config('audit.actor',?,true)",String.class,actor);
            return work.get();
        });
    }

    @Override public Resolved authenticate(String actor,String password){
        var accounts=readAs(actor,()->reads.queryForList("select password_hash,role,enabled from audit_login(?)",actor));
        if(accounts.isEmpty())throw new IdentityDeniedException(401,"BAD_CREDENTIALS","用户名或密码错误");
        var account=accounts.getFirst();
        if(!Boolean.TRUE.equals(account.get("enabled")))
            throw new IdentityDeniedException(403,"ACCOUNT_DISABLED","账号已停用");
        if(password==null||!encoder.matches(password,String.valueOf(account.get("password_hash"))))
            throw new IdentityDeniedException(401,"BAD_CREDENTIALS","用户名或密码错误");
        var personal=readAs(actor,()->reads.queryForList("select space from audit_identity_space(?,null,null)",String.class,actor));
        return new Resolved(personal.isEmpty()?"":personal.getFirst(),null,String.valueOf(account.get("role")),0);
    }

    @Override public Resolved resolve(String actor,String spaceKind,String spaceId,String organizationRole){
        var accounts=readAs(actor,()->reads.queryForList("select role,enabled from audit_login(?)",actor));
        if(accounts.isEmpty()||!Boolean.TRUE.equals(accounts.getFirst().get("enabled")))
            throw new IdentityDeniedException(403,"ACCOUNT_DISABLED","账号不存在或已停用");
        boolean personal="PERSONAL".equals(spaceKind);
        if(personal&&spaceId!=null&&!spaceId.isBlank()){
            var own=readAs(actor,()->reads.queryForList("select space from audit_identity_space(?,null,null)",String.class,actor));
            if(own.isEmpty()||!own.getFirst().equals(spaceId))
                throw new IdentityDeniedException(409,"SPACE_MISMATCH","个人空间与当前账号不一致");
        }
        String role=personal?null:memberRole(actor,spaceId);
        if(!personal){
            if(role==null)throw new IdentityDeniedException(409,"SPACE_MISMATCH","账号或工作空间权限已失效");
            if(organizationRole!=null&&!organizationRole.isBlank()&&!organizationRole.equals(role))
                throw new IdentityDeniedException(409,"SPACE_MISMATCH","成员角色已变化，请重新选择工作空间");
        }
        var rows=readAs(actor,()->reads.queryForList("select space from audit_identity_space(?,?,?)",String.class,actor,
            personal?null:spaceId,personal?null:role));
        if(rows.size()!=1)throw new IdentityDeniedException(409,"SPACE_MISMATCH","账号或工作空间权限已失效");
        String resolved=rows.getFirst();
        if(!personal&&role==null)throw new IdentityDeniedException(403,"MEMBERSHIP_REMOVED","成员权限已撤销");
        return new Resolved(resolved,role,String.valueOf(accounts.getFirst().get("role")),0);
    }

    @Override public Map<String,Object> spaces(String actor,String currentSpace){
        return readAs(actor,()->{
            var rows=reads.queryForList("""
                select o.name,m.role,m.space from membership m join organization o using(space)
                where m.username=? order by o.created_at
                """,actor);
            List<Map<String,Object>> members=List.of();
            if(currentSpace!=null&&!currentSpace.isBlank()&&"MANAGER".equals(memberRole(actor,currentSpace)))
                members=reads.queryForList("select username,role from membership where space=? order by username",currentSpace);
            return Map.of("spaces",rows,"members",members,"current",currentSpace==null?"":currentSpace);
        });
    }

    @Override public List<Map<String,Object>> users(String actor){
        return readAs(actor,()->{
            if(!Boolean.TRUE.equals(reads.queryForObject("select audit_platform_admin(?)",Boolean.class,actor)))
                throw new IdentityDeniedException(403,"ACTION_REVOKED","仅平台管理员可执行该目录操作");
            return reads.queryForList("select username,role,enabled from app_user order by username");
        });
    }

    @Override public Map<String,Object> register(String actor,String username,String password,String idempotencyKey){
        validateAccount(username,password);
        if(!actor.equals(username))throw new IdentityDeniedException(400,"VALIDATION_FAILED","注册信封 actor 与新账号不一致");
        Integer created=bound("user:"+username,actor,
            ()->jdbc.queryForObject("select audit_register_account(?,?)",Integer.class,username,encoder.encode(password)));
        if(created==null||created!=1)
            throw new IdentityDeniedException(409,"DUPLICATE_REQUEST","该用户名已被使用，请更换用户名或直接登录。");
        return Map.of("decision","ALLOW","actor",username,"space","user:"+username);
    }

    @Override public Map<String,Object> createOrganization(String actor,String name,String idempotencyKey){
        if(name==null||name.isBlank()||name.length()>80)
            throw new IdentityDeniedException(400,"VALIDATION_FAILED","企业名称需为 1 到 80 个字符");
        String id="org:"+UUID.randomUUID();
        bound(personalSpace(actor),actor,()->{
            jdbc.update("insert into organization(space,name,created_by) values(?,?,?)",id,name.strip(),actor);
            jdbc.update("insert into membership(space,username,role) values(?,?,'MANAGER')",id,actor);
            return null;
        });
        return Map.of("space",id);
    }

    @Override public Map<String,Object> invite(String actor,String space,String username,String role,String idempotencyKey){
        if(!MEMBER_ROLES.contains(role))throw new IdentityDeniedException(400,"VALIDATION_FAILED","角色无效");
        if(!"MANAGER".equals(memberRole(actor,space)))
            throw new IdentityDeniedException(403,"ACTION_REVOKED","仅企业管理员可邀请成员");
        if(!Boolean.TRUE.equals(readAs(actor,()->reads.queryForObject("select audit_account_invitable(?,?)",Boolean.class,username,space))))
            throw new IdentityDeniedException(400,"VALIDATION_FAILED","请核实受邀账号已注册、可用且尚未加入");
        String code=UUID.randomUUID().toString();
        bound(space,actor,()->jdbc.update(
            "insert into invitation(digest,space,recipient,role,expires_at) values(?,?,?,?,now()+interval '24 hours')",
            sha256(code.getBytes(StandardCharsets.UTF_8)),space,username,role));
        return Map.of("code",code,"expiresInSeconds",86400);
    }

    @Override public Map<String,Object> acceptInvitation(String actor,String code,String idempotencyKey){
        if(code==null||code.isBlank())throw new IdentityDeniedException(400,"VALIDATION_FAILED","缺少邀请码");
        String digest=sha256(code.strip().getBytes(StandardCharsets.UTF_8));
        var found=readAs(actor,()->reads.queryForList("select space,role from invitation where digest=? and recipient=? and expires_at>now() "
            +"and used_at is null",digest,actor));
        if(found.isEmpty())
            throw new IdentityDeniedException(400,"VALIDATION_FAILED","邀请码无效、已使用、已过期或账号不匹配");
        String space=String.valueOf(found.getFirst().get("space"));
        String role=String.valueOf(found.getFirst().get("role"));
        bound(space,actor,()->{
            int inserted=jdbc.update("insert into membership(space,username,role) values(?,?,?) on conflict do nothing",
                space,actor,role);
            if(inserted==0)throw new IdentityDeniedException(400,"VALIDATION_FAILED","已经加入该企业");
            jdbc.update("update invitation set used_at=now() where digest=?",digest);
            return null;
        });
        return Map.of("space",space);
    }

    @Override public Map<String,Object> removeMember(String actor,String space,String username,String idempotencyKey){
        if(!"MANAGER".equals(memberRole(actor,space)))
            throw new IdentityDeniedException(403,"ACTION_REVOKED","仅企业管理员可移除成员");
        Integer removed=bound(space,actor,()->jdbc.update(
            "delete from membership where space=? and username=? and role<>'MANAGER'",space,username));
        if(removed==null||removed!=1)
            throw new IdentityDeniedException(400,"VALIDATION_FAILED","无法移除此成员（不存在或为企业管理员）");
        bound(space,actor,()->jdbc.update("update invitation set used_at=now() where space=? and recipient=? and used_at is null",
            space,username));
        return Map.of("ok",true);
    }

    @Override public Map<String,Object> updateUser(String actor,String username,boolean enabled,String role,String idempotencyKey){
        if(!Set.of("OWNER","VIEWER","REVIEWER").contains(role))
            throw new IdentityDeniedException(400,"VALIDATION_FAILED","角色无效");
        if(!Boolean.TRUE.equals(readAs(actor,()->reads.queryForObject("select audit_platform_admin(?)",Boolean.class,actor))))
            throw new IdentityDeniedException(403,"ACTION_REVOKED","仅平台管理员可执行该目录操作");
        var spaces=readAs(actor,()->reads.queryForList("select space from app_user where username=?",String.class,username));
        if(spaces.isEmpty())throw new IdentityDeniedException(400,"VALIDATION_FAILED","账号不存在");
        Integer updated=bound(spaces.getFirst(),actor,()->jdbc.update("""
            update app_user set enabled=?,role=? where username=? and role<>'ADMIN'
             and ((space='team' and ?<>'OWNER') or (space<>'team' and ?='OWNER'))
            """,enabled,role,username,role,role));
        if(updated==null||updated!=1)throw new IdentityDeniedException(400,"VALIDATION_FAILED","不能跨空间授权");
        return Map.of("ok",true);
    }

    private String personalSpace(String actor){
        var rows=readAs(actor,()->reads.queryForList("select space from audit_identity_space(?,null,null)",String.class,actor));
        if(rows.isEmpty())throw new IdentityDeniedException(409,"SPACE_MISMATCH","账号或工作空间权限已失效");
        return rows.getFirst();
    }
    private <T> T bound(String space,String actor,java.util.function.Supplier<T> work){
        return com.example.freightaudit.security.IdentityContext.with(space,actor,null,work);
    }
    private String memberRole(String actor,String space){
        var rows=readAs(actor,()->reads.queryForList("select audit_member_role(?,?) as role",String.class,actor,space));
        return rows.isEmpty()?null:rows.getFirst();
    }
    private static void validateAccount(String username,String password){
        if(username==null||!username.matches("[a-zA-Z0-9_]{3,32}"))
            throw new IdentityDeniedException(400,"VALIDATION_FAILED","用户名需为 3 至 32 个英文字母、数字或下划线。");
        if(Set.of("admin","reviewer","viewer").contains(username.toLowerCase(Locale.ROOT)))
            throw new IdentityDeniedException(400,"VALIDATION_FAILED","该用户名为系统保留名");
        if(password==null||password.isBlank()||password.codePointCount(0,password.length())<8)
            throw new IdentityDeniedException(400,"VALIDATION_FAILED","密码至少需要 8 个字符，不能全为空格。");
        if(password.getBytes(StandardCharsets.UTF_8).length>72)
            throw new IdentityDeniedException(400,"VALIDATION_FAILED","密码过长，请缩短至 72 个字节以内。");
    }
    private static String sha256(byte[] bytes){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(Exception failure){throw new IllegalStateException("无法计算摘要",failure);}
    }

    /** 测试适配专用：绕过租户绑定直接取连接，只用于 SECURITY DEFINER 身份函数读取。 */
    private static final class RawDataSource extends org.springframework.jdbc.datasource.AbstractDataSource {
        private final javax.sql.DataSource source;
        RawDataSource(javax.sql.DataSource source){this.source=source;}
        @Override public java.sql.Connection getConnection() throws java.sql.SQLException{
            if(source instanceof com.example.freightaudit.security.TenantDataSource tenant)return tenant.rawConnection();
            return source.getConnection();
        }
        @Override public java.sql.Connection getConnection(String username,String password) throws java.sql.SQLException{
            if(source instanceof com.example.freightaudit.security.TenantDataSource tenant)return tenant.rawConnection();
            return source.getConnection(username,password);
        }
    }
}
