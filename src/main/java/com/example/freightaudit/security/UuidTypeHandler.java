package com.example.freightaudit.security;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/**
 * MyBatis 3.5.19 has no built-in java.util.UUID handler; PostgreSQL uuid columns are read
 * and written through the driver's native UUID support so read models keep UUID types.
 */
public final class UuidTypeHandler extends BaseTypeHandler<UUID> {
    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, UUID parameter, JdbcType jdbcType)
            throws SQLException {
        statement.setObject(index, parameter);
    }

    @Override
    public UUID getNullableResult(ResultSet rows, String columnName) throws SQLException {
        return rows.getObject(columnName, UUID.class);
    }

    @Override
    public UUID getNullableResult(ResultSet rows, int columnIndex) throws SQLException {
        return rows.getObject(columnIndex, UUID.class);
    }

    @Override
    public UUID getNullableResult(CallableStatement statement, int columnIndex) throws SQLException {
        return statement.getObject(columnIndex, UUID.class);
    }
}
