package com.example.freightaudit.audit.security.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

/** 告警/事件只读查询；raise/resolve/acknowledge/event 等写方法仍走原路径。 */
public interface AlertQueryMapper {
    List<Map<String,Object>> list(@Param("space") String space,@Param("state") String state,@Param("limit") int limit);

    Map<String,Object> summary(@Param("space") String space);

    List<Map<String,Object>> traceEvents(@Param("space") String space,@Param("businessId") String businessId,
            @Param("pattern") String pattern,@Param("limit") int limit);

    List<Map<String,Object>> traceAlerts(@Param("space") String space,@Param("businessId") String businessId,
            @Param("limit") int limit);
}
