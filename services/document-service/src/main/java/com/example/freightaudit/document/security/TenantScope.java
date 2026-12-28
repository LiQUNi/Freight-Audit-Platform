package com.example.freightaudit.document.security;

import com.example.freightaudit.document.security.mapper.TenantContextMapper;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 每个操作在自己连接的事务内设置 RLS 上下文；document 库只接受由此构造的 space。 */
@Component
public class TenantScope {
    private final PlatformTransactionManager manager;
    private final TenantContextMapper scope;
    public TenantScope(PlatformTransactionManager manager,TenantContextMapper scope){this.manager=manager;this.scope=scope;}
    public <T> T read(TenantContext context,Supplier<T> action){return execute(context,true,action);}
    public <T> T write(TenantContext context,Supplier<T> action){return execute(context,false,action);}
    /** 系统租约恢复：只由本服务枚举任务 ID，不模拟用户身份。 */
    public <T> T system(String space,Supplier<T> action){
        var transaction=new TransactionTemplate(manager);
        return transaction.execute(status->{
            scope.bindScope(space,"system");
            return action.get();
        });
    }
    private <T> T execute(TenantContext context,boolean readOnly,Supplier<T> action){
        if(context==null)throw new IllegalArgumentException("缺少已验证的租户上下文");
        var transaction=new TransactionTemplate(manager);
        transaction.setReadOnly(readOnly);
        return transaction.execute(status->{
            scope.bindScope(context.tenant(),context.actor());
            return action.get();
        });
    }
}
