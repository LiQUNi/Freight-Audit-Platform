package com.example.freightaudit.security.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-B：legacy 业务告警与业务编号追踪（J0264–J0270）。 */
public interface AlertMapper {
    int alertRaise(@Param("id") UUID id,@Param("space") String space,@Param("type") String type,
            @Param("businessId") String businessId,@Param("code") String code,@Param("severity") String severity,
            @Param("message") String message,@Param("detail") String detail);

    List<UUID> alertOpenId(@Param("space") String space,@Param("type") String type,
            @Param("businessId") String businessId,@Param("code") String code);

    int alertEvent(@Param("actor") String actor,@Param("action") String action,@Param("resourceId") String resourceId,
            @Param("detail") String detail,@Param("space") String space);

    List<UUID> alertResolveIds(@Param("space") String space,@Param("businessId") String businessId,
            @Param("prefix") String prefix);

    int alertResolveId(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id);

    int alertAcknowledge(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id);

    int alertResolve(@Param("actor") String actor,@Param("detail") String detail,@Param("space") String space,
            @Param("id") UUID id);

    List<Map<String,Object>> alertList(@Param("space") String space,@Param("state") String state,
            @Param("limit") int limit);

    List<Map<String,Object>> alertSummary(@Param("space") String space);

    List<Map<String,Object>> alertTraceEvents(@Param("space") String space,@Param("id") String id,
            @Param("like") String like,@Param("limit") int limit);

    List<Map<String,Object>> alertTraceAlerts(@Param("space") String space,@Param("id") String id,
            @Param("limit") int limit);

    List<Map<String,Object>> alertBusinessId(@Param("space") String space,@Param("id") UUID id);
}
