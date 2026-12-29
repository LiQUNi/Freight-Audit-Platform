package com.example.freightaudit.dispute.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-C：legacy 函件本地回退路径（案件/草稿/登记事实）。 */
public interface DisputeLegacyMapper {
    List<String> disputeLegacyRunStatus(@Param("run") UUID run);

    int disputeLegacyInsertCase(@Param("id") UUID id,@Param("run") UUID run,@Param("tracking") String tracking);

    List<Map<String,Object>> disputeLegacyCaseByRunTracking(@Param("run") UUID run,@Param("tracking") String tracking);

    List<Map<String,Object>> disputeLegacyCaseById(@Param("id") UUID id);

    int disputeLegacyUpdateDraft(@Param("draft") String draft,@Param("actor") String actor,@Param("id") UUID id,
            @Param("version") long version);

    List<Map<String,Object>> disputeLegacyLockCase(@Param("id") UUID id);

    List<String> disputeLegacyResultBody(@Param("run") UUID run,@Param("tracking") String tracking);

    int disputeLegacyInsertClaim(@Param("space") String space,@Param("evidence") String evidence,
            @Param("caseId") UUID caseId);

    int disputeLegacyMarkSent(@Param("actor") String actor,@Param("id") UUID id);
}
