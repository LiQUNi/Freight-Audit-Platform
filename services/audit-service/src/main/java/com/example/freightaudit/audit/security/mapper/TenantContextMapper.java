package com.example.freightaudit.audit.security.mapper;

import org.apache.ibatis.annotations.Param;

/**
 * 事务内 RLS 上下文绑定。语句以 select set_config(...,true) 实现，
 * 必须在首条业务 SQL 之前、且在同一连接同一事务内执行（affectData 保证清缓存与写语义）。
 */
public interface TenantContextMapper {
    void bindScope(@Param("tenant") String tenant,@Param("actor") String actor);
    void bindTimeouts(@Param("millis") String millis);
}
