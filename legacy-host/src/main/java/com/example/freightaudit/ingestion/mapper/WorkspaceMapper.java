package com.example.freightaudit.ingestion.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-B：legacy 工作台投影、设置与动作审计（J0235–J0245）。 */
public interface WorkspaceMapper {
    List<Map<String,Object>> workspaceDatasets(@Param("space") String space);

    List<String> workspaceRunStatus(@Param("space") String space,@Param("run") UUID run);

    List<Map<String,Object>> workspaceRuns(@Param("space") String space);

    List<Map<String,Object>> workspaceCarriers(@Param("space") String space);

    List<Map<String,Object>> workspaceDatasetBody(@Param("space") String space,@Param("dataset") UUID dataset);

    List<Map<String,Object>> workspaceExtractions(@Param("space") String space);

    List<Map<String,Object>> workspaceEvents(@Param("space") String space);

    List<Map<String,Object>> workspaceCases(@Param("space") String space);

    int workspaceSchedule(@Param("enabled") boolean enabled,@Param("dataset") UUID dataset,@Param("space") String space);

    int workspaceCarrierUpsert(@Param("space") String space,@Param("code") String code,@Param("name") String name);

    int workspaceEvent(@Param("actor") String actor,@Param("action") String action,@Param("resourceId") String resourceId,
            @Param("detail") String detail,@Param("space") String space);
}
