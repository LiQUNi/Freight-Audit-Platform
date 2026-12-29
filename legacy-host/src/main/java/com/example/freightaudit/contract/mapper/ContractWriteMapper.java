package com.example.freightaudit.contract.mapper;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-A：legacy 合同状态机、字段复核与候选页块（J0022–J0053）。 */
public interface ContractWriteMapper {
    List<Map<String,Object>> contractLock(@Param("space") String space,@Param("id") UUID id);

    List<UUID> contractDraftCandidate(@Param("space") String space,@Param("candidate") UUID candidate);

    int contractInsertDraft(@Param("id") UUID id,@Param("space") String space,@Param("carrier") String carrier,
            @Param("contract") String contract,@Param("route") String route,@Param("service") String service,
            @Param("currency") String currency,@Param("from") LocalDate from,@Param("through") LocalDate through,
            @Param("divisor") int divisor,@Param("payload") String payload,@Param("author") String author,
            @Param("candidateId") UUID candidateId);

    int contractInsertRevision(@Param("id") UUID id,@Param("space") String space,@Param("carrier") String carrier,
            @Param("contract") String contract,@Param("route") String route,@Param("service") String service,
            @Param("currency") String currency,@Param("from") LocalDate from,@Param("through") LocalDate through,
            @Param("divisor") int divisor,@Param("payload") String payload,@Param("author") String author,
            @Param("candidateId") UUID candidateId,@Param("revisionNo") int revisionNo,
            @Param("supersedesId") UUID supersedesId);

    int contractMarkRevised(@Param("space") String space,@Param("id") UUID id,@Param("status") String status);

    int contractSubmit(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id,
            @Param("status") String status);

    int contractApprove(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id);

    int contractReturnToDraft(@Param("actor") String actor,@Param("note") String note,@Param("space") String space,
            @Param("id") UUID id);

    Object contractLockTenant(@Param("space") String space);

    int contractPublish(@Param("actor") String actor,@Param("id") UUID id,@Param("space") String space);

    int contractWithdraw(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id);

    int contractCountEvidence(@Param("space") String space,@Param("versionId") UUID versionId,@Param("terms") String terms);

    List<Map<String,Object>> contractReviews(@Param("space") String space,@Param("versionId") UUID versionId);

    int contractInsertReview(@Param("id") UUID id,@Param("space") String space,@Param("versionId") UUID versionId,
            @Param("candidateId") UUID candidateId,@Param("terms") String terms,
            @Param("sourceHash") String sourceHash,@Param("items") String items,
            @Param("reviewer") String reviewer,@Param("sourceKind") String sourceKind);

    List<Map<String,Object>> contractVersionForReview(@Param("space") String space,@Param("version") UUID version,
            @Param("lock") boolean lock);

    int contractInsertCandidate(@Param("id") UUID id,@Param("space") String space,@Param("actor") String actor,
            @Param("hash") String hash,@Param("source") String source,@Param("prediction") String prediction,
            @Param("model") String model,@Param("prompt") String prompt,@Param("filename") String filename,
            @Param("sourceBytes") byte[] sourceBytes,@Param("parseStatus") String parseStatus,
            @Param("parseDiagnostic") String parseDiagnostic,@Param("parseMetrics") String parseMetrics);

    int contractInsertPage(@Param("space") String space,@Param("candidate") UUID candidate,@Param("page") int page,
            @Param("width") int width,@Param("height") int height,@Param("method") String method,
            @Param("text") String text,@Param("anchors") String anchors,@Param("image") byte[] image);

    List<UUID> contractCandidateExists(@Param("space") String space,@Param("candidate") UUID candidate);

    List<Map<String,Object>> contractPages(@Param("space") String space,@Param("candidate") UUID candidate);

    int contractInsertCandidateKind(@Param("id") UUID id,@Param("space") String space,@Param("actor") String actor,
            @Param("hash") String hash,@Param("source") String source,@Param("filename") String filename,
            @Param("kind") String kind);

    int contractInsertBlock(@Param("space") String space,@Param("candidate") UUID candidate,@Param("block") int block,
            @Param("kind") String kind,@Param("label") String label,@Param("text") String text,
            @Param("anchors") String anchors);

    int contractInsertBlockImage(@Param("space") String space,@Param("candidate") UUID candidate,@Param("block") int block,
            @Param("kind") String kind,@Param("label") String label,@Param("text") String text,
            @Param("anchors") String anchors,@Param("image") byte[] image,@Param("width") int width,
            @Param("height") int height);

    List<UUID> contractDocxCandidateExists(@Param("space") String space,@Param("candidate") UUID candidate);

    List<Map<String,Object>> contractBlocks(@Param("space") String space,@Param("candidate") UUID candidate);

    List<Integer> contractBlockNumber(@Param("space") String space,@Param("candidate") UUID candidate,
            @Param("block") int block);

    List<Map<String,Object>> contractBlockImage(@Param("space") String space,@Param("candidate") UUID candidate,
            @Param("block") int block);

    List<String> contractSourceKind(@Param("space") String space,@Param("candidate") UUID candidate);

    List<Integer> contractPageNumber(@Param("space") String space,@Param("candidate") UUID candidate,
            @Param("page") int page);

    List<Map<String,Object>> contractPageImage(@Param("space") String space,@Param("candidate") UUID candidate,
            @Param("page") int page);

    int contractEvent(@Param("actor") String actor,@Param("action") String action,
            @Param("resourceId") String resourceId,@Param("detail") String detail,@Param("space") String space);
}
