package com.example.freightaudit.document.domain.mapper;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** 不可变候选/页块证据/账单信封写入；图片 bytea 用 BinaryContent 流式写入。 */
public interface CandidateWriterMapper {
    int insertPage(@Param("space") String space,@Param("candidateId") UUID candidateId,@Param("pageNumber") int pageNumber,
            @Param("width") int width,@Param("height") int height,@Param("method") String method,
            @Param("textContent") String textContent,@Param("anchors") String anchors,@Param("image") BinaryContent image);

    int insertBlockText(@Param("space") String space,@Param("candidateId") UUID candidateId,
            @Param("blockNumber") int blockNumber,@Param("kind") String kind,@Param("label") String label,
            @Param("textContent") String textContent,@Param("anchors") String anchors);

    int insertBlockImage(@Param("space") String space,@Param("candidateId") UUID candidateId,
            @Param("blockNumber") int blockNumber,@Param("kind") String kind,@Param("label") String label,
            @Param("textContent") String textContent,@Param("anchors") String anchors,
            @Param("image") BinaryContent image,@Param("width") int width,@Param("height") int height);

    List<UUID> candidateSourceIds(@Param("space") String space,@Param("sha256") String sha256);

    int insertSourceDocumentWithCandidate(@Param("id") UUID id,@Param("space") String space,
            @Param("sha256") String sha256,@Param("mediaType") String mediaType,@Param("filename") String filename,
            @Param("byteSize") long byteSize,@Param("actor") String actor,@Param("candidateId") UUID candidateId);

    int insertBillCandidate(@Param("id") UUID id,@Param("space") String space,@Param("taskId") UUID taskId,
            @Param("candidateId") UUID candidateId,@Param("sourceDocumentId") UUID sourceDocumentId,
            @Param("sourceKind") String sourceKind,@Param("actor") String actor);

    int insertCandidateSync(@Param("id") UUID id,@Param("space") String space,@Param("actor") String actor,
            @Param("hash") String hash,@Param("maskedSource") String maskedSource,@Param("prediction") String prediction,
            @Param("model") String model,@Param("promptVersion") String promptVersion,@Param("filename") String filename,
            @Param("bytes") byte[] bytes,@Param("parseStatus") String parseStatus,
            @Param("parseDiagnostic") String parseDiagnostic,@Param("parseMetrics") String parseMetrics);

    int insertCandidateManual(@Param("id") UUID id,@Param("space") String space,@Param("actor") String actor,
            @Param("hash") String hash,@Param("maskedSource") String maskedSource,@Param("filename") String filename,
            @Param("kind") String kind,@Param("purpose") String purpose);

    int insertEvent(@Param("actor") String actor,@Param("action") String action,@Param("resourceId") String resourceId,
            @Param("detail") String detail,@Param("space") String space);
}
