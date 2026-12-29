package com.example.freightaudit.audit.ingestion.mapper;

import org.apache.ibatis.annotations.Param;

/** 审计事件写入（P4-C，J0515）；调用方仍决定事务、租户与 actor 语义。 */
public interface AuditEventMapper {
    int insert(@Param("space") String space,@Param("actor") String actor,@Param("action") String action,
            @Param("resource") String resource,@Param("detail") String detail);
}
