package com.example.freightaudit.reconciliation.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-B：legacy 复算调度意图、领取与终态（J0271–J0320）。 */
public interface ReconciliationDispatchMapper {
    int dispatchActiveRunCount(@Param("space") String space,@Param("input") UUID input,@Param("run") UUID run);

    List<Map<String,Object>> dispatchExisting(@Param("space") String space,@Param("run") UUID run);

    List<Boolean> dispatchTransportDead(@Param("space") String space,@Param("dispatch") UUID dispatch);

    int dispatchSupersede(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> dispatchLockCapacity(@Param("space") String space);

    long dispatchPendingCount(@Param("space") String space);

    int dispatchInsert(@Param("space") String space,@Param("id") UUID id,@Param("run") UUID run,
            @Param("actor") String actor,@Param("role") String role,@Param("kind") String kind);

    int dispatchRunQueued(@Param("space") String space,@Param("run") UUID run);

    List<Map<String,Object>> dispatchClaim(@Param("owner") String owner);

    List<Map<String,Object>> dispatchClaimed(@Param("space") String space,@Param("id") UUID id,
            @Param("owner") String owner);

    List<Map<String,Object>> dispatchTargets(@Param("space") String space,@Param("id") UUID id,
            @Param("owner") String owner);

    List<UUID> dispatchLockInput(@Param("space") String space,@Param("input") UUID input);

    List<UUID> dispatchLockRun(@Param("space") String space,@Param("run") UUID run);

    List<Map<String,Object>> dispatchLockDispatch(@Param("space") String space,@Param("id") UUID id,
            @Param("owner") String owner);

    List<Map<String,Object>> dispatchRunState(@Param("space") String space,@Param("run") UUID run);

    int dispatchFinishUpdate(@Param("target") String target,@Param("errorCode") String errorCode,
            @Param("space") String space,@Param("id") UUID id,@Param("owner") String owner);

    int dispatchRetryRun(@Param("space") String space,@Param("run") UUID run);

    int dispatchFailRun(@Param("diagnostic") String diagnostic,@Param("space") String space,@Param("run") UUID run);

    int dispatchAlert(@Param("space") String space,@Param("businessId") String businessId,
            @Param("detail") String detail);

    int dispatchEvent(@Param("space") String space,@Param("run") String run,@Param("detail") String detail);
}
