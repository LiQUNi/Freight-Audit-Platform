package com.example.freightaudit.audit.security;

import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * audit 的业务事务：在取得连接后、执行语句前绑定已复核的租户上下文并设置 RLS 变量。
 * audit 不接受浏览器会话；上下文只来自签名信封 + identity 复核结果。
 */
@Component
public class TenantTransactions {
    private final PlatformTransactionManager manager;
    private final JdbcTemplate jdbc;
    public TenantTransactions(PlatformTransactionManager manager,JdbcTemplate jdbc){this.manager=manager;this.jdbc=jdbc;}
    public <T> T read(TenantContext context,Supplier<T> action){return execute(context,true,action);}
    public <T> T write(TenantContext context,Supplier<T> action){return execute(context,false,action);}
    public <T> T readSnapshot(TenantContext context,Supplier<T> action){
        return execute(context,true,org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ,0,action);
    }
    public <T> T execution(TenantContext context,int seconds,Supplier<T> action){
        if(seconds<1||seconds>3600)throw new IllegalArgumentException("执行事务时限无效");
        return execute(context,false,org.springframework.transaction.TransactionDefinition.ISOLATION_DEFAULT,seconds,action);
    }
    /** 系统租约恢复：只由本服务枚举 run ID，不模拟用户身份。 */
    public <T> T recovery(String space,Supplier<T> action){
        if(space==null||space.isBlank())throw new AccessDeniedException("后台任务缺少租户");
        var transaction=new TransactionTemplate(manager);
        return transaction.execute(status->{
            jdbc.queryForObject("select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)",
                (rs,index)->rs.getString(1),space,"system");
            return action.get();
        });
    }
    private <T> T execute(TenantContext context,boolean readOnly,Supplier<T> action){
        return execute(context,readOnly,org.springframework.transaction.TransactionDefinition.ISOLATION_DEFAULT,0,action);
    }
    private <T> T execute(TenantContext context,boolean readOnly,int isolation,int seconds,Supplier<T> action){
        if(context==null||context.space()==null||context.space().isBlank())
            throw new AccessDeniedException("缺少已验证的租户上下文");
        return IdentityContext.with(context.space(),context.actor(),context.role(),()->{
            var transaction=new TransactionTemplate(manager);
            transaction.setReadOnly(readOnly);
            transaction.setIsolationLevel(isolation);
            if(seconds>0)transaction.setTimeout(seconds);
            return transaction.execute(status->{
                jdbc.queryForObject("select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)",
                    (rs,index)->rs.getString(1),context.space(),context.actor());
                if(seconds>0)jdbc.queryForObject("select set_config('statement_timeout',?,true),set_config('idle_in_transaction_session_timeout',?,true)",
                    (rs,index)->rs.getString(1),String.valueOf(seconds*1000),String.valueOf(seconds*1000));
                return action.get();
            });
        });
    }
}
