package com.example.freightaudit.security;

import java.util.function.Supplier;

/**
 * 已解析身份（space/actor/角色）的线程绑定：只由已验证的入口写入——
 * 每请求身份复核过滤器、TenantTransactions 的业务事务、后台任务/恢复用的 inWorker。
 * 连接池取连接时直接使用该绑定设置 RLS 上下文，不再于连接期查询身份表。
 */
public final class IdentityContext {
    public record Identity(String space,String actor,String organizationRole) {}
    private static final ThreadLocal<Identity> CURRENT=new ThreadLocal<>();
    private IdentityContext() {}

    public static Identity current(){return CURRENT.get();}

    /** 清理当前线程绑定（测试/线程池回收用）。 */
    public static void clear(){CURRENT.remove();}

    public static <T> T with(String space,String actor,String organizationRole,Supplier<T> work){
        Identity before=CURRENT.get();
        try{
            CURRENT.set(new Identity(space==null?"":space,actor==null?"":actor,organizationRole));
            return work.get();
        }finally{
            if(before==null)CURRENT.remove();else CURRENT.set(before);
        }
    }

    /** 请求级绑定：调用方必须在 finally/close 中恢复，避免线程复用串租户。 */
    public static Scope open(String space,String actor,String organizationRole){
        Identity before=CURRENT.get();
        CURRENT.set(new Identity(space==null?"":space,actor==null?"":actor,organizationRole));
        return ()->{
            if(before==null)CURRENT.remove();else CURRENT.set(before);
        };
    }

    public interface Scope extends AutoCloseable {
        @Override void close();
    }
}
