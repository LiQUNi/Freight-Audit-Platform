package com.example.freightaudit.reconciliation.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-B：legacy 复算消息账本领取、确认与对账函数（J0321–J0345）。 */
public interface ReconciliationOutboxMapper {
    List<Map<String,Object>> outboxClaim(@Param("owner") String owner);

    List<Map<String,Object>> outboxClaimedRow(@Param("space") String space,@Param("eventId") UUID eventId,
            @Param("owner") String owner);

    int outboxPublished(@Param("confirmed") boolean confirmed,@Param("failure") String failure,
            @Param("space") String space,@Param("eventId") UUID eventId,@Param("owner") String owner);

    List<Map<String,Object>> outboxSpace(@Param("eventId") UUID eventId,@Param("dispatchId") UUID dispatchId,
            @Param("runId") UUID runId,@Param("generation") long generation);

    List<Map<String,Object>> outboxClaimDispatch(@Param("owner") String owner,@Param("id") UUID id);

    int outboxDeferIfReady(@Param("space") String space,@Param("eventId") UUID eventId);

    List<Map<String,Object>> outboxReconcile(@Param("backlog") Boolean backlog);

    List<String> outboxMetrics();
}
