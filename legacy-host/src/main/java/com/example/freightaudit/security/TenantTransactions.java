package com.example.freightaudit.security;

import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class TenantTransactions {
    private final PlatformTransactionManager manager;
    private final JdbcTemplate jdbc;
    private final TenantAccess access;
    public TenantTransactions(PlatformTransactionManager manager,JdbcTemplate jdbc,TenantAccess access){this.manager=manager;this.jdbc=jdbc;this.access=access;}
    public <T> T read(TenantContext context,Supplier<T> action){return execute(context,true,action);}
    public <T> T write(TenantContext context,Supplier<T> action){return execute(context,false,action);}
    public <T> T execution(TenantContext context,int seconds,Supplier<T> action){
        if(seconds<1||seconds>3600)throw new IllegalArgumentException("执行事务时限无效");
        return execute(context,false,org.springframework.transaction.TransactionDefinition.ISOLATION_DEFAULT,seconds,action);
    }
    /** System lease recovery only: caller enumerates IDs through audit_open_runs(),
     * then changes that run's lease/status and audit event atomically. No user impersonation. */
    public <T> T recovery(String space,Supplier<T> action){
        var previous=org.springframework.security.core.context.SecurityContextHolder.getContext();
        try{
            org.springframework.security.core.context.SecurityContextHolder.setContext(
                org.springframework.security.core.context.SecurityContextHolder.createEmptyContext());
            return TenantDataSource.inWorker(space,()->new TransactionTemplate(manager).execute(status->action.get()));
        }finally{org.springframework.security.core.context.SecurityContextHolder.setContext(previous);}
    }
    public <T> T readSnapshot(TenantContext context,Supplier<T> action){
        return execute(context,true,org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ,action);
    }
    private <T> T execute(TenantContext context,boolean readOnly,Supplier<T> action){
        return execute(context,readOnly,org.springframework.transaction.TransactionDefinition.ISOLATION_DEFAULT,action);
    }
    private <T> T execute(TenantContext context,boolean readOnly,int isolation,Supplier<T> action) {
        return execute(context,readOnly,isolation,0,action);
    }
    private <T> T execute(TenantContext context,boolean readOnly,int isolation,int seconds,Supplier<T> action) {
        if(context==null)throw new org.springframework.security.access.AccessDeniedException("缺少租户上下文");
        return IdentityContext.with(context.tenant(),context.actor(),context.organizationRole(),()->{
            // 复核在任何数据库连接取得之前完成：identity 调用不占用连接，也不在事务内发起外部调用。
            access.revalidate(context);
            var transaction=new TransactionTemplate(manager);transaction.setReadOnly(readOnly);transaction.setIsolationLevel(isolation);
            if(seconds>0)transaction.setTimeout(seconds);
            return transaction.execute(status->{
                jdbc.queryForObject("select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)",
                    (rs,index)->rs.getString(1),context.tenant(),context.actor());
                if(seconds>0)jdbc.queryForObject("select set_config('statement_timeout',?,true),set_config('idle_in_transaction_session_timeout',?,true)",
                    (rs,index)->rs.getString(1),String.valueOf(seconds*1000),String.valueOf(seconds*1000));
                return action.get();
            });
        });
    }
}
