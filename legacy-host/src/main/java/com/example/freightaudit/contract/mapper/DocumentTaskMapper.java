package com.example.freightaudit.contract.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-A：legacy 文档任务收据、租约、队列函数与原件字节（J0054–J0089）。 */
public interface DocumentTaskMapper {
    List<Map<String,Object>> taskExisting(@Param("space") String space,@Param("kind") String kind,@Param("sha256") String sha256);

    int taskPendingCount(@Param("space") String space);

    int taskSavedCount(@Param("space") String space);

    long taskUsedBytes(@Param("space") String space);

    int taskBacklog();

    long taskInstanceBytes();

    List<UUID> taskSourceId(@Param("space") String space,@Param("kind") String kind,@Param("sha256") String sha256);

    int taskInsertSource(@Param("id") UUID id,@Param("space") String space,@Param("kind") String kind,
            @Param("sha256") String sha256,@Param("mediaType") String mediaType,@Param("filename") String filename,
            @Param("size") long size,@Param("actor") String actor,@Param("content") byte[] content);

    int taskInsertTask(@Param("id") UUID id,@Param("space") String space,@Param("kind") String kind,
            @Param("sha256") String sha256,@Param("filename") String filename,@Param("mediaType") String mediaType,
            @Param("size") long size,@Param("source") UUID source,@Param("actor") String actor,
            @Param("role") String role,@Param("context") String context);

    int taskInsertTaskImage(@Param("space") String space,@Param("task") UUID task,@Param("ordinal") int ordinal,
            @Param("source") UUID source);

    List<UUID> taskImageParts(@Param("space") String space,@Param("task") UUID task);

    List<String> taskContext(@Param("space") String space,@Param("task") UUID task);

    List<Map<String,Object>> taskSourceContent(@Param("space") String space,@Param("source") UUID source);

    List<Map<String,Object>> taskFind(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> taskRecent(@Param("space") String space,@Param("limit") int limit);

    int taskClaim(@Param("owner") String owner,@Param("leaseSeconds") int leaseSeconds,@Param("space") String space,
            @Param("id") UUID id);

    int taskProgress(@Param("done") int done,@Param("total") int total,@Param("space") String space,
            @Param("id") UUID id);

    int taskReady(@Param("candidate") UUID candidate,@Param("pages") int pages,@Param("metrics") String metrics,
            @Param("space") String space,@Param("id") UUID id);

    int taskFail(@Param("reason") String reason,@Param("metrics") String metrics,@Param("space") String space,
            @Param("id") UUID id);

    int taskCompleteCancel(@Param("space") String space,@Param("id") UUID id);

    List<UUID> taskSourceForCandidate(@Param("space") String space,@Param("candidate") UUID candidate);

    int taskCancelQueued(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id);

    int taskRequestCancelRunning(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id);

    List<Boolean> taskCancellationRequested(@Param("space") String space,@Param("id") UUID id);

    Boolean taskCancelOutsideTenant(@Param("task") UUID task,@Param("reason") String reason);

    List<Map<String,Object>> taskQueued();

    Integer taskRecover(@Param("force") boolean force);

    List<Map<String,Object>> taskAlertState(@Param("space") String space,@Param("id") UUID id);

    int taskEvent(@Param("actor") String actor,@Param("action") String action,
            @Param("resourceId") String resourceId,@Param("detail") String detail,@Param("space") String space);
}
