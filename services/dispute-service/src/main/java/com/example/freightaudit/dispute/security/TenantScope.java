package com.example.freightaudit.dispute.security;

import com.example.freightaudit.dispute.security.mapper.TenantContextMapper;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 每个操作在自己连接的事务内设置 RLS 上下文；dispute 库只接受已验证信封构造的 space。 */
@Component
public class TenantScope {
    private final PlatformTransactionManager manager;
    private final TenantContextMapper scope;
    public TenantScope(PlatformTransactionManager manager,TenantContextMapper scope){this.manager=manager;this.scope=scope;}
    public <T> T read(TenantContext context,Supplier<T> action){return execute(context,true,action);}
    public <T> T write(TenantContext context,Supplier<T> action){return execute(context,false,action);}
    private <T> T execute(TenantContext context,boolean readOnly,Supplier<T> action){
        if(context==null||context.space()==null||context.space().isBlank())
            throw DisputeApiException.validation("缺少已验证的租户上下文");
        var transaction=new TransactionTemplate(manager);
        transaction.setReadOnly(readOnly);
        return transaction.execute(status->{
            scope.bindScope(context.space(),context.actor());
            return action.get();
        });
    }
}
