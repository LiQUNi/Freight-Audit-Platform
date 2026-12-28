package com.example.freightaudit.audit.reconciliation.mapper;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Collection;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.TypeHandler;

/** 将文本集合绑定为 PostgreSQL text[]（createArrayOf），与 uuid[] 成对 unnest 或 = any 使用。 */
public final class TextListTypeHandler implements TypeHandler<Collection<String>> {
    @Override
    public void setParameter(PreparedStatement statement,int index,Collection<String> parameter,JdbcType jdbcType) throws SQLException {
        if(parameter==null){statement.setNull(index,Types.ARRAY);return;}
        statement.setArray(index,statement.getConnection().createArrayOf("text",parameter.toArray()));
    }
    @Override
    public Collection<String> getResult(ResultSet result,String column) throws SQLException {
        throw new UnsupportedOperationException("仅用于参数绑定");
    }
    @Override
    public Collection<String> getResult(ResultSet result,int column) throws SQLException {
        throw new UnsupportedOperationException("仅用于参数绑定");
    }
    @Override
    public Collection<String> getResult(CallableStatement statement,int column) throws SQLException {
        throw new UnsupportedOperationException("仅用于参数绑定");
    }
}
