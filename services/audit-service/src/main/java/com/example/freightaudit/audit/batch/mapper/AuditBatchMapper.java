package com.example.freightaudit.audit.batch.mapper;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 旧数据集 run（Spring Batch 兼容路径）与目录扫描（P4-D，J0428–J0439）。
 * 语句顺序、`where` 条件与 0 行语义与原 `store.jdbc()` 调用一致；事务由调用方（tasklet/租户目录）决定。
 */
public interface AuditBatchMapper {
    int updateProgress(@Param("run") UUID run,@Param("completed") int completed);

    int completeRun(@Param("run") UUID run,@Param("statistics") String statistics);

    int insertRun(@Param("run") UUID run,@Param("dataset") UUID dataset,@Param("asOf") LocalDate asOf,
            @Param("actor") String actor);

    int setJobExecution(@Param("run") UUID run,@Param("execution") Object execution);

    int failRun(@Param("run") UUID run,@Param("message") String message);

    List<Map<String,Object>> openRuns();

    int legacyRunCount(@Param("run") UUID run);

    int failLegacyOrphan(@Param("run") UUID run,@Param("message") String message);

    int failStaleLegacyRun(@Param("run") UUID run,@Param("message") String message);

    List<Map<String,Object>> dueDatasets();

    String status(@Param("run") UUID run);

    /** 手工重启：仅 FAILED 可回 STARTING，返回 dataset_id；0 行由调用者转 404。 */
    UUID restartFailedRun(@Param("run") UUID run);
}
