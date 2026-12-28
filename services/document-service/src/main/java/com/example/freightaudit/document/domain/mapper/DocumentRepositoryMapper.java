package com.example.freightaudit.document.domain.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.session.ResultHandler;

/**
 * 文档任务/原件/候选读模型与状态写入；原件 bytea 走 BinaryContent/BinaryStream 流式处理器，
 * 不在内存整块复制。租户上下文仍由 TenantScope 在事务内绑定。
 */
public interface DocumentRepositoryMapper {
    List<Map<String,Object>> activeTasks(@Param("space") String space,@Param("kind") String kind,@Param("sha256") String sha256);

    int countPending(@Param("space") String space);

    int countSaved(@Param("space") String space);

    Long sumSourceBytes(@Param("space") String space);

    Long instanceDocumentBytes();

    Integer documentBacklog();

    List<UUID> sourceIds(@Param("space") String space,@Param("kind") String kind,@Param("sha256") String sha256);

    int insertSourceDocumentWithContent(@Param("id") UUID id,@Param("space") String space,@Param("kind") String kind,
            @Param("sha256") String sha256,@Param("mediaType") String mediaType,@Param("filename") String filename,
            @Param("byteSize") long byteSize,@Param("actor") String actor,@Param("content") BinaryContent content);

    int insertTask(@Param("id") UUID id,@Param("space") String space,@Param("kind") String kind,
            @Param("sha256") String sha256,@Param("filename") String filename,@Param("mediaType") String mediaType,
            @Param("byteSize") long byteSize,@Param("sourceId") UUID sourceId,@Param("actor") String actor,
            @Param("role") String role,@Param("context") String context);

    int insertTaskImage(@Param("space") String space,@Param("taskId") UUID taskId,@Param("ordinal") int ordinal,
            @Param("sourceId") UUID sourceId);

    int insertEvent(@Param("actor") String actor,@Param("action") String action,@Param("resourceId") String resourceId,
            @Param("detail") String detail,@Param("space") String space);

    List<UUID> imageParts(@Param("space") String space,@Param("task") UUID task);

    String taskContext(@Param("space") String space,@Param("id") UUID id);

    void streamSourceContent(@Param("space") String space,@Param("id") UUID id,ResultHandler<BinaryStream> handler);

    void streamCandidateSource(@Param("space") String space,@Param("id") UUID id,ResultHandler<BinaryStream> handler);

    Map<String,Object> findTask(@Param("space") String space,@Param("id") UUID id);

    int insertOutbox(@Param("eventId") UUID eventId,@Param("space") String space,
            @Param("aggregateId") UUID aggregateId,@Param("payload") String payload);

    Map<String,Object> candidateOriginal(@Param("space") String space,@Param("candidate") UUID candidate);

    Map<String,Object> candidateOriginalSync(@Param("space") String space,@Param("candidate") UUID candidate);

    Integer candidateExists(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> pages(@Param("space") String space,@Param("candidate") UUID candidate);

    List<Map<String,Object>> blocks(@Param("space") String space,@Param("candidate") UUID candidate);

    void streamPageImage(@Param("space") String space,@Param("candidate") UUID candidate,@Param("page") int page,
            ResultHandler<BinaryStream> handler);

    void streamBlockImage(@Param("space") String space,@Param("candidate") UUID candidate,@Param("block") int block,
            ResultHandler<BinaryStream> handler);

    List<Map<String,Object>> recent(@Param("space") String space,@Param("limit") int limit);

    int claim(@Param("owner") String owner,@Param("leaseSeconds") int leaseSeconds,
            @Param("space") String space,@Param("id") UUID id);

    int progress(@Param("done") int done,@Param("total") int total,
            @Param("space") String space,@Param("id") UUID id,@Param("lease") String lease);

    int ready(@Param("candidate") UUID candidate,@Param("pages") int pages,@Param("metrics") String metrics,
            @Param("space") String space,@Param("id") UUID id,@Param("lease") String lease);

    int fail(@Param("reason") String reason,@Param("metrics") String metrics,
            @Param("space") String space,@Param("id") UUID id,@Param("lease") String lease);

    int completeCancel(@Param("space") String space,@Param("id") UUID id,@Param("lease") String lease);

    int cancelling(@Param("reason") String reason,@Param("space") String space,@Param("id") UUID id);

    UUID sourceForCandidate(@Param("space") String space,@Param("candidate") UUID candidate);

    String taskStatus(@Param("space") String space,@Param("id") UUID id);

    int cancelQueued(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id);

    int requestCancel(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id);

    Boolean cancelRequested(@Param("space") String space,@Param("id") UUID id);

    void streamSourceBytes(@Param("space") String space,@Param("id") UUID id,ResultHandler<BinaryStream> handler);

    Boolean cancelOutsideTenant(@Param("task") UUID task,@Param("reason") String reason);

    Integer recover(@Param("force") boolean force);

    List<Map<String,Object>> handoffQueue(@Param("limit") int limit);
}
