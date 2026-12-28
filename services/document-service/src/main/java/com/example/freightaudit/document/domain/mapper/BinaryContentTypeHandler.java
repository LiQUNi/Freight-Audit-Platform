package com.example.freightaudit.document.domain.mapper;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/** 写入 bytea 时使用驱动流式 setBinaryStream，避免整块 byte[] 复制。 */
public class BinaryContentTypeHandler extends BaseTypeHandler<BinaryContent> {
    @Override public void setNonNullParameter(PreparedStatement ps,int i,BinaryContent parameter,JdbcType jdbcType)
            throws SQLException {
        ps.setBinaryStream(i,parameter.stream(),parameter.size());
    }
    @Override public void setParameter(PreparedStatement ps,int i,BinaryContent parameter,JdbcType jdbcType)
            throws SQLException {
        if(parameter==null)ps.setNull(i,Types.BINARY);
        else setNonNullParameter(ps,i,parameter,jdbcType);
    }
    @Override public BinaryContent getNullableResult(ResultSet rs,String columnName){
        throw new UnsupportedOperationException("write-only streaming handler");
    }
    @Override public BinaryContent getNullableResult(ResultSet rs,int columnIndex){
        throw new UnsupportedOperationException("write-only streaming handler");
    }
    @Override public BinaryContent getNullableResult(CallableStatement cs,int columnIndex){
        throw new UnsupportedOperationException("write-only streaming handler");
    }
}
