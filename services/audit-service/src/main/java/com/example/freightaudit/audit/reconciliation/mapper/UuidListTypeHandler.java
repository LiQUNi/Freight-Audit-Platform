package com.example.freightaudit.audit.reconciliation.mapper;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Collection;
import java.util.UUID;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.TypeHandler;

/** 将 UUID 集合绑定为 PostgreSQL uuid[]（createArrayOf），供 unnest 成对查询与 = any 使用。 */
public final class UuidListTypeHandler implements TypeHandler<Collection<UUID>> {
    @Override
    public void setParameter(PreparedStatement statement,int index,Collection<UUID> parameter,JdbcType jdbcType) throws SQLException {
        if(parameter==null){statement.setNull(index,Types.ARRAY);return;}
        statement.setArray(index,statement.getConnection().createArrayOf("uuid",parameter.toArray()));
    }
    @Override
    public Collection<UUID> getResult(ResultSet result,String column) throws SQLException {
        throw new UnsupportedOperationException("仅用于参数绑定");
    }
    @Override
    public Collection<UUID> getResult(ResultSet result,int column) throws SQLException {
        throw new UnsupportedOperationException("仅用于参数绑定");
    }
    @Override
    public Collection<UUID> getResult(CallableStatement statement,int column) throws SQLException {
        throw new UnsupportedOperationException("仅用于参数绑定");
    }
}
