package com.example.freightaudit.security;

import java.lang.reflect.*;
import java.sql.*;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.security.core.context.SecurityContextHolder;

/** Binds RLS context to the same connection and transaction as each JDBC operation. */
public final class TenantDataSource extends AbstractDataSource implements AutoCloseable {
    private final DataSource delegate;
    private static final ThreadLocal<String> worker=new ThreadLocal<>();
    public TenantDataSource(DataSource delegate) {this.delegate=delegate;}

    public static <T> T inWorker(String tenant,java.util.function.Supplier<T> work) {
        if(tenant==null||tenant.isBlank())throw new IllegalArgumentException("后台任务缺少租户");
        String before=worker.get();
        try{worker.set(tenant);return work.get();}
        finally{if(before==null)worker.remove();else worker.set(before);}
    }
    /** Unscoped connection for infrastructure probes that must not depend on tenant context (health select 1). */
    public Connection rawConnection() throws SQLException {return delegate.getConnection();}
    @Override public Connection getConnection() throws SQLException {return scoped(delegate.getConnection());}
    @Override public Connection getConnection(String username,String password) throws SQLException {return scoped(delegate.getConnection(username,password));}
    @Override public <T> T unwrap(Class<T> type) throws SQLException {return type.isInstance(this)?type.cast(this):delegate.unwrap(type);}
    @Override public boolean isWrapperFor(Class<?> type) throws SQLException {return type.isInstance(this)||delegate.isWrapperFor(type);}
    @Override public void close() throws Exception {if(delegate instanceof AutoCloseable c)c.close();}

    private record Identity(String tenant,String actor) {}
    private static Identity identity(Connection raw) throws SQLException {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if(auth==null||!auth.isAuthenticated()||auth instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)
            return new Identity(java.util.Objects.toString(worker.get(),""),"");
        var org=auth.getDetails() instanceof SecurityConfiguration.Organization o?o:null;
        try(var statement=raw.prepareStatement("select space from audit_identity_space(?,?,?)")) {
            statement.setString(1,auth.getName());
            statement.setString(2,org==null?null:org.space());statement.setString(3,org==null?null:org.role());
            try(var rows=statement.executeQuery()){
                if(!rows.next())throw new org.springframework.security.access.AccessDeniedException("账号或企业成员权限已失效");
                return new Identity(rows.getString(1),auth.getName());
            }
        }
    }
    private static Connection scoped(Connection raw) {
        var handler=new InvocationHandler(){
            boolean initialized,ownedTransaction,closed;
            private void initialize() throws SQLException {
                if(initialized)return;
                if(raw.getAutoCommit()){raw.setAutoCommit(false);ownedTransaction=true;}
                var identity=identity(raw);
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
