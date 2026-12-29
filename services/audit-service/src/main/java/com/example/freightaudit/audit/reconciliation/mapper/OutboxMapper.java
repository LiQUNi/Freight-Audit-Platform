package com.example.freightaudit.audit.reconciliation.mapper;

import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 复算 Outbox 账本（P4-B 起，J0666–J0673 分属 B/E 两批）。
 * 本批只含消息消费前的调度领取（J0670）：函数内互斥、skip locked 与租约不变。
 */
public interface OutboxMapper {
    Map<String,Object> claimDispatch(@Param("owner") String owner,@Param("dispatch") UUID dispatch);

    /* ---------- 发布/重试（P4-E，J0666–J0673） ---------- */

    java.util.List<Map<String,Object>> claim(@Param("owner") String owner);

    Map<String,Object> sending(@Param("space") String space,@Param("event") UUID event,@Param("owner") String owner);

    int published(@Param("space") String space,@Param("event") UUID event,@Param("owner") String owner,
            @Param("confirmed") boolean confirmed,@Param("failure") String failure);

    String messageSpace(@Param("event") UUID event,@Param("dispatch") UUID dispatch,@Param("run") UUID run,
            @Param("generation") long generation);

    int deferIfReady(@Param("space") String space,@Param("event") UUID event);

    Object reconcile(@Param("backlog") Boolean backlog);

    String metrics();
}
