package com.example.freightaudit.document.domain.mapper;

import java.io.InputStream;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/** 读取 bytea 时返回驱动二进制流，不在内存中整块复制。 */
public class BinaryStreamTypeHandler extends BaseTypeHandler<InputStream> {
    @Override public void setNonNullParameter(PreparedStatement ps,int i,InputStream parameter,JdbcType jdbcType){
        throw new UnsupportedOperationException("read-only streaming handler");
    }
    @Override public InputStream getNullableResult(ResultSet rs,String columnName) throws SQLException {
        return rs.getBinaryStream(columnName);
    }
    @Override public InputStream getNullableResult(ResultSet rs,int columnIndex) throws SQLException {
        return rs.getBinaryStream(columnIndex);
    }
    @Override public InputStream getNullableResult(CallableStatement cs,int columnIndex) throws SQLException {
        Object value=cs.getObject(columnIndex);
        if(value==null)return null;
        if(value instanceof java.sql.Blob blob)return blob.getBinaryStream();
        return (InputStream)value;
    }
}
