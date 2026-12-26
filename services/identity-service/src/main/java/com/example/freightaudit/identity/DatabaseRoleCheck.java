package com.example.freightaudit.identity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 启动即核对运行账号：identity 运行角色不得是 superuser、BYPASSRLS 或业务表 owner。
 * 目录表由 SECURITY DEFINER 函数读取；运行账号只有策略内权限。
 */
@Component
public class DatabaseRoleCheck implements ApplicationRunner {
    private static final Logger log=LoggerFactory.getLogger(DatabaseRoleCheck.class);
    private final JdbcTemplate jdbc;
    private final boolean allowOwner;
    public DatabaseRoleCheck(JdbcTemplate jdbc,@Value("${identity.database-allow-owner:false}") boolean allowOwner){
        this.jdbc=jdbc;this.allowOwner=allowOwner;
    }
    @Override public void run(ApplicationArguments arguments){
        var role=jdbc.queryForMap("""
            select current_user as name,r.rolsuper,r.rolbypassrls,
             (select count(*) from pg_tables where schemaname='public' and tableowner=current_user) as owned
            from pg_roles r where r.rolname=current_user
            """);
        boolean superuser=Boolean.TRUE.equals(role.get("rolsuper")),bypass=Boolean.TRUE.equals(role.get("rolbypassrls"));
        long owned=((Number)role.get("owned")).longValue();
        String name=String.valueOf(role.get("name"));
        if(allowOwner){
            log.warn("identity 运行账号 {} 的强隔离检查已显式放开（allow-owner=true）：super={} bypassRls={} 自有表={}",name,superuser,bypass,owned);
            return;
        }
        if(superuser||bypass||owned>0)
            throw new IllegalStateException("identity 运行账号必须是非 superuser、非 BYPASSRLS 且不拥有业务表："
                +name+"（super="+superuser+",bypassRls="+bypass+",ownedTables="+owned+"）");
        log.info("identity 运行账号 {} 通过隔离检查",name);
    }
}
