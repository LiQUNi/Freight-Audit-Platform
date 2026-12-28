package com.example.freightaudit.identity.security.mapper;

import org.apache.ibatis.annotations.Param;

/**
 * 事务内租户/动作变量绑定。语句以 select set_config(...,true) 实现，
 * 必须在首条业务 SQL 之前、且在同一连接同一事务内执行（affectData 保证清缓存与写语义）。
 */
public interface TenantContextMapper {
    void bindTenant(@Param("tenant") String tenant);
    void bindActor(@Param("actor") String actor);
}
