package com.example.freightaudit.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration
public class RuntimeDatabaseGuard {
    @Bean @Order(Ordered.HIGHEST_PRECEDENCE)
    ApplicationRunner requireRuntimeRole(JdbcTemplate jdbc,@Value("${audit.bootstrap-only:false}") boolean bootstrap,
            @Value("${audit.database-allow-owner:false}") boolean allowOwner) {
        return args->{
            if(bootstrap||allowOwner)return;
            boolean privileged=Boolean.TRUE.equals(jdbc.queryForObject("""
                select r.rolsuper or r.rolbypassrls or exists(
                    select 1 from pg_class c join pg_namespace n on n.oid=c.relnamespace
                    where n.nspname='public' and c.relkind in ('r','p','v','S') and c.relowner=r.oid)
                from pg_roles r where r.rolname=current_user
                """,Boolean.class));
            if(privileged)throw new IllegalStateException("运行账号不得拥有业务表、SUPERUSER或BYPASSRLS；请先执行独立迁移/初始化并使用运行账号启动");
        };
    }
}
