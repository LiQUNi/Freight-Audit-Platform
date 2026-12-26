package com.example.freightaudit.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 启动即核对：audit 运行账号不得是 superuser、BYPASSRLS 或本库业务表 owner（V3-INV-02）。 */
@Component
public class DatabaseRoleCheck implements ApplicationRunner {
    private static final Logger log=LoggerFactory.getLogger(DatabaseRoleCheck.class);
    private final JdbcTemplate jdbc;
    private final boolean allowOwner;
    public DatabaseRoleCheck(JdbcTemplate jdbc,@Value("${audit.database-allow-owner:false}") boolean allowOwner){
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
            log.warn("audit 运行账号 {} 的强隔离检查已显式放开（allow-owner=true）：super={} bypassRls={} 自有表={}",name,superuser,bypass,owned);
            return;
        }
        if(superuser||bypass||owned>0)
            throw new IllegalStateException("audit 运行账号必须是非 superuser、非 BYPASSRLS 且不拥有业务表："
                +name+"（super="+superuser+",bypassRls="+bypass+",ownedTables="+owned+"）");
        log.info("audit 运行账号 {} 通过隔离检查",name);
    }
}
