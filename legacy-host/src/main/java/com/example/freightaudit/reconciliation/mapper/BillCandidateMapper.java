package com.example.freightaudit.reconciliation.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-A：legacy 账单候选、页证据、明细行与确认 CAS（J0246–J0263）。 */
public interface BillCandidateMapper {
    int billInsertCandidate(@Param("id") UUID id,@Param("space") String space,@Param("actor") String actor,
            @Param("hash") String hash,@Param("source") String source,@Param("filename") String filename,
            @Param("sourceKind") String sourceKind);

    int billInsertPage(@Param("space") String space,@Param("candidate") UUID candidate,@Param("page") int page,
            @Param("width") int width,@Param("height") int height,@Param("method") String method,
            @Param("text") String text,@Param("anchors") String anchors,@Param("image") byte[] image);

    int billInsertBill(@Param("id") UUID id,@Param("space") String space,@Param("task") UUID task,
            @Param("candidate") UUID candidate,@Param("source") UUID source,@Param("carrier") String carrier,
            @Param("contract") String contract,@Param("statement") String statement,@Param("sourceKind") String sourceKind,
            @Param("actor") String actor);

    List<Map<String,Object>> billList(@Param("space") String space);

    List<Map<String,Object>> billByTask(@Param("space") String space,@Param("task") UUID task);

    List<Map<String,Object>> billBySource(@Param("space") String space,@Param("source") UUID source);

    int billInsertStatementCandidate(@Param("id") UUID id,@Param("space") String space,@Param("source") UUID source,
            @Param("carrier") String carrier,@Param("contract") String contract,@Param("statement") String statement,
            @Param("sourceKind") String sourceKind,@Param("actor") String actor);

    List<Map<String,Object>> billHeaderLock(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> billHeaderRead(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> billDetailLines(@Param("space") String space,@Param("billId") UUID billId);

    List<Map<String,Object>> billDetailPages(@Param("space") String space,@Param("candidate") UUID candidate);

    List<String> billPageAnchors(@Param("space") String space,@Param("candidate") UUID candidate,@Param("page") int page);

    List<Map<String,Object>> billLines(@Param("space") String space,@Param("billId") UUID billId);

    int billDeleteLines(@Param("space") String space,@Param("billId") UUID billId);

    int billInsertLine(@Param("space") String space,@Param("billId") UUID billId,@Param("number") int number,
            @Param("externalLineId") String externalLineId,@Param("trackingRaw") String trackingRaw,
            @Param("trackingNormalized") String trackingNormalized,@Param("fee") String fee,
            @Param("kind") String kind,@Param("reference") String reference,@Param("grams") int grams,
            @Param("amountCents") int amountCents,@Param("page") Integer page,@Param("anchors") String anchors,
            @Param("note") String note);

    int billConfirmed(@Param("actor") String actor,@Param("input") UUID input,@Param("space") String space,
            @Param("id") UUID id);

    List<UUID> billSourceDocument(@Param("space") String space,@Param("id") UUID id);

    int billEvent(@Param("actor") String actor,@Param("action") String action,
            @Param("resourceId") String resourceId,@Param("detail") String detail,@Param("space") String space);
}
