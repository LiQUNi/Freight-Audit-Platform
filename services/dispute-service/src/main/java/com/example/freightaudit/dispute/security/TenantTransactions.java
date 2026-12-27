package com.example.freightaudit.dispute.security;

import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * dispute 的业务事务：取得连接后、执行语句前绑定已复核租户上下文并设置 RLS 变量。
 * 金额、占用、案件状态与本地事件在同一事务提交；跨服务的准入与复核都在事务外完成。
 */
@Component
public class TenantTransactions {
    private final PlatformTransactionManager manager;
    private final JdbcTemplate jdbc;
    public TenantTransactions(PlatformTransactionManager manager,JdbcTemplate jdbc){this.manager=manager;this.jdbc=jdbc;}
    public <T> T read(TenantContext context,Supplier<T> action){return execute(context,true,action);}
    public <T> T write(TenantContext context,Supplier<T> action){return execute(context,false,action);}
    public <T> T readSnapshot(TenantContext context,Supplier<T> action){
        return execute(context,true,org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ,action);
    }
    /** 后台补偿（绑定/释放重试）：只按本库记录重建租户，不模拟用户角色。 */
    public <T> T system(String space,Supplier<T> action){
        if(space==null||space.isBlank())throw new AccessDeniedException("后台任务缺少租户");
        return IdentityContext.with(space,"system",null,null,()->{
            var transaction=new TransactionTemplate(manager);
            return transaction.execute(status->{
                setContext(space,"system");
                return action.get();
            });
        });
    }
    private <T> T execute(TenantContext context,boolean readOnly,Supplier<T> action){
        return execute(context,readOnly,org.springframework.transaction.TransactionDefinition.ISOLATION_DEFAULT,action);
    }
    private <T> T execute(TenantContext context,boolean readOnly,int isolation,Supplier<T> action){
        if(context==null||context.space()==null||context.space().isBlank())
            throw new AccessDeniedException("缺少已验证的租户上下文");
        return IdentityContext.with(context.space(),context.actor(),context.organizationRole(),context.platformRole(),()->{
            var transaction=new TransactionTemplate(manager);
            transaction.setReadOnly(readOnly);
            transaction.setIsolationLevel(isolation);
            return transaction.execute(status->{
                setContext(context.space(),context.actor());
                return action.get();
            });
        });
    }
    private void setContext(String space,String actor){
        jdbc.queryForObject("select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)",
            (rs,index)->rs.getString(1),space,actor);
    }
}
