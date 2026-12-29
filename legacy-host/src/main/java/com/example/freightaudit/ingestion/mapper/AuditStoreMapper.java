package com.example.freightaudit.ingestion.mapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-B：legacy 数据集/结果/批次/详情读模型与事件（J0006–J0017、J0186–J0210）。 */
public interface AuditStoreMapper {
    List<UUID> auditRequireRun(@Param("run") UUID run,@Param("space") String space);

    List<UUID> auditRequireCase(@Param("caseId") UUID caseId);

    int auditInsertDataset(@Param("id") UUID id,@Param("name") String name,@Param("kind") String kind,
            @Param("sha256") String sha256,@Param("payload") String payload,@Param("actor") String actor,
            @Param("space") String space);

    List<UUID> auditDatasetId(@Param("kind") String kind,@Param("sha256") String sha256,@Param("space") String space);

    List<Map<String,Object>> auditDatasetBody(@Param("id") UUID id,@Param("space") String space);

    List<Map<String,Object>> auditDatasets(@Param("space") String space);

    int auditSaveResult(@Param("run") UUID run,@Param("tracking") String tracking,@Param("currency") String currency,
            @Param("status") String status,@Param("recoverable") BigDecimal recoverable,@Param("body") String body);

    int auditSaveResults(@Param("rows") List<Map<String,Object>> rows);

    List<String> auditResultBodies(@Param("run") UUID run);

    List<String> auditResultBody(@Param("run") UUID run,@Param("tracking") String tracking);

    List<Map<String,Object>> auditRuns(@Param("space") String space);

    int auditRecoveryEvent(@Param("action") String action,@Param("run") String run,@Param("detail") String detail);

    int auditEvent(@Param("actor") String actor,@Param("action") String action,@Param("resourceId") String resourceId,
            @Param("detail") String detail,@Param("space") String space);

    /* AuditBatch legacy Spring Batch path */
    int auditRunProgress(@Param("end") int end,@Param("run") UUID run);

    int auditRunComplete(@Param("statistics") String statistics,@Param("run") UUID run);

    int auditRunCreate(@Param("run") UUID run,@Param("dataset") UUID dataset,@Param("asOf") LocalDate asOf,
            @Param("actor") String actor);

    int auditRunJobExecution(@Param("execution") long execution,@Param("run") UUID run);

    int auditRunFail(@Param("error") String error,@Param("run") UUID run);

    List<Map<String,Object>> auditOpenRuns();

    int auditLegacyRunCount(@Param("run") UUID run);

    int auditFailOrphanLegacy(@Param("error") String error,@Param("run") UUID run);

    int auditFailStaleRun(@Param("error") String error,@Param("run") UUID run);

    List<Map<String,Object>> auditDueDatasets();

    List<String> auditRunStatusById(@Param("run") UUID run);

    /* AuditApplicationService legacy views */
    List<Boolean> auditPriorByKey(@Param("space") String space,@Param("body") String body);

    List<Boolean> auditPriorByResult(@Param("space") String space,@Param("run") UUID run,@Param("tracking") String tracking);

    List<Map<String,Object>> auditCaseByTracking(@Param("space") String space,@Param("run") UUID run,
            @Param("tracking") String tracking);

    List<Map<String,Object>> auditRestartRun(@Param("id") UUID id);

    List<Map<String,Object>> auditResultPageRows(@Param("run") UUID run,@Param("limit") int limit,
            @Param("offset") int offset);

    List<Map<String,Object>> auditResultPageRowsFiltered(@Param("run") UUID run,@Param("q") String q,
            @Param("limit") int limit,@Param("offset") int offset);

    List<Map<String,Object>> auditRunCompletedCount(@Param("run") UUID run);

    List<Long> auditResultCountFiltered(@Param("run") UUID run,@Param("q") String q);

    List<Map<String,Object>> auditExtractionSaved(@Param("id") UUID id,@Param("space") String space);

    List<Map<String,Object>> auditCaseDraft(@Param("id") UUID id);

    List<Map<String,Object>> auditCaseRedirect(@Param("id") UUID id);

    Integer auditProbe();

    /* ParcelImportApplicationService published terms */
    List<String> auditPublishedTerms(@Param("space") String space,@Param("carrier") String carrier,
            @Param("contract") String contract,@Param("divisor") int divisor);
}
