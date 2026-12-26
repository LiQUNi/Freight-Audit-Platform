package com.example.freightaudit.security;

import java.sql.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.*;

/** One-shot bootstrap runs with migration credentials, then the process exits. */
@Configuration
public class RuntimeDatabaseProvisioner {
    @Bean @Order(Ordered.HIGHEST_PRECEDENCE+1)
    ApplicationRunner grantRuntime(JdbcTemplate jdbc,@Value("${audit.bootstrap-only:false}") boolean bootstrap,
            @Value("${audit.runtime-role:freight_runtime}") String role,@Value("${audit.runtime-password:}") String password) {
        return args->{
            if(!bootstrap)return;
            if(!role.matches("[a-z][a-z0-9_]{2,62}")||password.length()<16)throw new IllegalArgumentException("初始化需指定独立运行角色和至少16字符密码");
            // Execute on the raw statement callback so SQL logging never includes the password.
            jdbc.execute((ConnectionCallback<Void>)connection->{
                String current;
                try(var statement=connection.createStatement();var rows=statement.executeQuery("select current_user")){rows.next();current=rows.getString(1);}
                if(role.equals(current))throw new IllegalArgumentException("迁移账号和运行账号必须分离");
                boolean exists;
                try(var statement=connection.prepareStatement("select rolsuper or rolbypassrls or rolcreaterole or rolcreatedb or exists(select 1 from pg_auth_members where member=pg_roles.oid) or exists(select 1 from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relowner=pg_roles.oid) from pg_roles where rolname=?")){
                    statement.setString(1,role);
                    try(var rows=statement.executeQuery()){
                        exists=rows.next();if(exists&&rows.getBoolean(1))throw new IllegalArgumentException("拒绝修改已有特权角色，请创建专用运行角色");
                    }
                }
                String literal;
                try(var statement=connection.prepareStatement("select quote_literal(?)")){
                    statement.setString(1,password);try(var rows=statement.executeQuery()){rows.next();literal=rows.getString(1);}
                }
                String identifier='"'+role+'"';
                try(var statement=connection.createStatement()){
                    statement.execute((exists?"alter":"create")+" role "+identifier+" login nosuperuser nobypassrls nocreatedb nocreaterole password "+literal);
                    statement.execute("revoke create on schema public from public");
                    statement.execute("grant usage on schema public to "+identifier);
                    var tables=new ArrayList<String>();
                    try(var rows=statement.executeQuery("select quote_ident(c.relname) from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relkind='r' and c.relname not in ('reconciliation_resource_lock','reconciliation_dispatch_capacity') and (c.relrowsecurity or c.relname like 'batch\\_%' escape '\\')")){
                        while(rows.next())tables.add(rows.getString(1));
                    }
                    for(String table:tables)statement.execute("grant select,insert,update,delete on "+table+" to "+identifier);
                    statement.execute("grant usage,select on all sequences in schema public to "+identifier);
                    statement.execute("grant select on recovery_balance to "+identifier);
                    // V3-03-D：运行账号不再获得任何身份函数 EXECUTE（audit_login / audit_identity_space /
                    // audit_register_account / audit_member_role / audit_initial_manager / audit_invitation_consumed /
                    // audit_account_invitable / audit_platform_admin）。身份唯一写者是 identity 服务，
                    // 回退到旧函数的代码路径应直接 permission denied，而不是静默双写。
                    for(String function:List.of("claim_key(jsonb)","audit_due_datasets()","audit_open_runs()",
                        "audit_document_queue()","audit_document_backlog()","audit_recover_document_tasks(boolean)",
                        "audit_source_document_bytes()","audit_lock_reconciliation_resources(text,jsonb)",
                        "audit_assert_reconciliation_writable(text,jsonb)","audit_lock_dispatch_capacity(text)","audit_claim_reconciliation_dispatch(text)",
                        "audit_claim_reconciliation_dispatch_for(text,uuid)","audit_claim_reconciliation_outbox(text)",
                        "audit_message_dispatch(uuid,uuid,uuid,bigint)","audit_reconcile_reconciliation_outbox(boolean)",
                        "audit_reconciliation_metrics()","audit_align_reconciliation_dispatch_claim(uuid,integer)",
                        "audit_cancel_document_task(uuid,character varying)"))
                        statement.execute("grant execute on function "+function+" to "+identifier);
                }
                return null;
            });
        };
    }
}
