package com.example.freightaudit.security;

import java.lang.reflect.*;
import java.sql.*;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.security.core.context.SecurityContextHolder;

/** Binds RLS context to the same connection and transaction as each JDBC operation. */
public final class TenantDataSource extends AbstractDataSource implements AutoCloseable {
    private final DataSource delegate;
    public TenantDataSource(DataSource delegate) {this.delegate=delegate;}

    public static <T> T inWorker(String tenant,java.util.function.Supplier<T> work) {
        if(tenant==null||tenant.isBlank())throw new IllegalArgumentException("后台任务缺少租户");
        return IdentityContext.with(tenant,"",null,work);
    }
    /** Unscoped connection for infrastructure probes that must not depend on tenant context (health select 1). */
    public Connection rawConnection() throws SQLException {return delegate.getConnection();}
    @Override public Connection getConnection() throws SQLException {return scoped(delegate.getConnection());}
    @Override public Connection getConnection(String username,String password) throws SQLException {return scoped(delegate.getConnection(username,password));}
    @Override public <T> T unwrap(Class<T> type) throws SQLException {return type.isInstance(this)?type.cast(this):delegate.unwrap(type);}
    @Override public boolean isWrapperFor(Class<?> type) throws SQLException {return type.isInstance(this)||delegate.isWrapperFor(type);}
    @Override public void close() throws Exception {if(delegate instanceof AutoCloseable c)c.close();}

    private record Identity(String tenant,String actor) {}
    /**
     * V3-03-C：连接期不再查询身份表。租户上下文只来自已解析身份的线程绑定
     * （请求复核过滤器、TenantTransactions、inWorker/恢复），未绑定且已认证时直接拒绝。
     */
    private static Identity identity() {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        boolean authenticated=auth!=null&&auth.isAuthenticated()
            &&!(auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken);
        var bound=IdentityContext.current();
        if(bound!=null&&!bound.space().isBlank()){
            // 已认证会话只能用与本人一致的绑定（请求/事务绑定携带 actor）；后台 worker 绑定（无 actor）不得切换已认证会话。
            if(!authenticated||(!bound.actor().isBlank()&&bound.actor().equals(auth.getName())))
                return new Identity(bound.space(),bound.actor());
        }
        if(authenticated)throw new org.springframework.security.access.AccessDeniedException("缺少已解析的租户上下文，已拒绝数据库访问");
        return new Identity("","");
    }
    private static Connection scoped(Connection raw) {
        var handler=new InvocationHandler(){
            boolean initialized,ownedTransaction,closed;
            private void initialize() throws SQLException {
                if(initialized)return;
                if(raw.getAutoCommit()){raw.setAutoCommit(false);ownedTransaction=true;}
                var identity=identity();
                try(var statement=raw.prepareStatement("select set_config('audit.tenant',?,true),set_config('audit.actor',?,true)")){
                    statement.setString(1,identity.tenant());statement.setString(2,identity.actor());statement.execute();
                }
                initialized=true;
            }
            @Override public Object invoke(Object proxy,Method method,Object[] args) throws Throwable {
                String name=method.getName();
                if(name.equals("close")){
                    if(closed)return null;
                    closed=true;
                    try{if(ownedTransaction&&initialized)raw.commit();}
                    catch(SQLException failure){try{raw.rollback();}catch(SQLException suppressed){failure.addSuppressed(suppressed);}throw failure;}
                    finally{try{if(ownedTransaction)raw.setAutoCommit(true);}finally{raw.close();}}
                    return null;
                }
                if(name.equals("isClosed"))return closed||raw.isClosed();
                if(name.equals("equals"))return proxy==args[0];
                if(name.equals("hashCode"))return System.identityHashCode(proxy);
                if(name.equals("toString"))return "TenantConnection";
                try{
                    if(name.equals("prepareStatement")||name.equals("prepareCall")||name.equals("createStatement"))initialize();
                    Object result=method.invoke(raw,args);
                    if(name.equals("commit")||name.equals("rollback")||name.equals("setAutoCommit"))initialized=false;
                    return result;
                }catch(InvocationTargetException e){throw e.getCause();}
            }
        };
        return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},handler);
    }
}
