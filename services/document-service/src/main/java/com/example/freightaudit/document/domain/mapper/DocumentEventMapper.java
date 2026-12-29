package com.example.freightaudit.document.domain.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** ExtractionReady outbox 发布器函数调用；函数为 security definer，跨空间读取由数据库约束。 */
public interface DocumentEventMapper {
    List<Map<String,Object>> outboxEvent(@Param("eventId") UUID eventId);

    List<Map<String,Object>> pending(@Param("limit") int limit);

    Boolean delivered(@Param("eventId") UUID eventId);

    Boolean failed(@Param("eventId") UUID eventId,@Param("error") String error);
}
