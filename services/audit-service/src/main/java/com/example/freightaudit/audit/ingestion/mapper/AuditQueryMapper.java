package com.example.freightaudit.audit.ingestion.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * audit 普通只读查询（dataset/audit_run/shipment_result）。
 * 写、行锁、批量与发布门槛仍走原路径；显式租户条件与 RLS 语义保持不变。
 */
public interface AuditQueryMapper {
    String datasetBody(@Param("id") UUID id,@Param("space") String space);

    List<Map<String,Object>> datasets(@Param("space") String space);

    List<String> resultBodies(@Param("run") UUID run);

    String resultBody(@Param("run") UUID run,@Param("tracking") String tracking);

    List<Map<String,Object>> runs(@Param("space") String space);

    List<String> resultPage(@Param("run") UUID run,@Param("search") String search,
            @Param("size") int size,@Param("from") int from);

    Long completedCount(@Param("run") UUID run);

    long countMatchingResults(@Param("run") UUID run,@Param("search") String search);

    String runStatus(@Param("run") UUID run);
}
