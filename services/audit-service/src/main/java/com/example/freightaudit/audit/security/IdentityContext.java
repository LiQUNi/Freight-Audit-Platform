package com.example.freightaudit.audit.security;

import java.util.function.Supplier;

/**
 * 已解析身份的线程绑定：只由签名信封复核后的内部入口写入。
 * 连接池取连接时直接使用该绑定设置 RLS 上下文，不在连接期查询身份表。
 */
public final class IdentityContext {
    /** organizationRole 只为企业空间；platformRole 只为个人空间（与 identity 复核响应一致）。 */
    public record Identity(String space,String actor,String organizationRole,String platformRole) {}
    private static final ThreadLocal<Identity> CURRENT=new ThreadLocal<>();
    private IdentityContext() {}

    public static Identity current(){return CURRENT.get();}

    /** 清理当前线程绑定（测试/线程池回收用）。 */
    public static void clear(){CURRENT.remove();}

    public static <T> T with(String space,String actor,String organizationRole,Supplier<T> work){
        return with(space,actor,organizationRole,null,work);
    }

    public static <T> T with(String space,String actor,String organizationRole,String platformRole,Supplier<T> work){
        Identity before=CURRENT.get();
        try{
            CURRENT.set(new Identity(space==null?"":space,actor==null?"":actor,organizationRole,platformRole));
            return work.get();
        }finally{
            if(before==null)CURRENT.remove();else CURRENT.set(before);
        }
    }

    /** 请求级绑定：调用方必须在 finally/close 中恢复，避免线程复用串租户。 */
    public static Scope open(Identity identity){
        Identity before=CURRENT.get();
        CURRENT.set(identity);
        return ()->{
            if(before==null)CURRENT.remove();else CURRENT.set(before);
        };
    }

    public interface Scope extends AutoCloseable {
        @Override void close();
    }
}
