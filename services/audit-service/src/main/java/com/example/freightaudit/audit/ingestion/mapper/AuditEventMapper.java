package com.example.freightaudit.audit.ingestion.mapper;

import org.apache.ibatis.annotations.Param;

/** 审计事件写入（P4-C，J0515）；调用方仍决定事务、租户与 actor 语义。 */
public interface AuditEventMapper {
    int insert(@Param("space") String space,@Param("actor") String actor,@Param("action") String action,
            @Param("resource") String resource,@Param("detail") String detail);

    /** P6-D：启动恢复事件，space 由批次所属数据集决定而非调用方声明。 */
    int recovery(@Param("action") String action,@Param("run") String run,@Param("detail") String detail);
}
