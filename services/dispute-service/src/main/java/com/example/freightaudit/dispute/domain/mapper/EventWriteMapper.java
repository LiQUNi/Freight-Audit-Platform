package com.example.freightaudit.dispute.domain.mapper;

import org.apache.ibatis.annotations.Param;

/** dispute 审计事件写入（P5-B～D 唯一 owner）：事务、actor 与 space 由调用方已验证的上下文决定。 */
public interface EventWriteMapper {
    int insert(@Param("space") String space,@Param("actor") String actor,@Param("action") String action,
            @Param("resource") String resource,@Param("detail") String detail);
}
