package com.example.freightaudit.audit.reconciliation.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** 账单复核候选与明细行（P3-A）；行锁、状态 CAS 与审计事件保持原 JDBC 语义。 */
public interface BillCandidateMapper {
    List<Map<String,Object>> list(@Param("space") String space);

    List<Map<String,Object>> byTask(@Param("space") String space,@Param("task") UUID task);

    List<Map<String,Object>> bySource(@Param("space") String space,@Param("source") UUID source);

    int insertStatementCandidate(@Param("id") UUID id,@Param("space") String space,@Param("source") UUID source,
            @Param("carrier") String carrier,@Param("contract") String contract,@Param("statement") String statement,
            @Param("sourceKind") String sourceKind,@Param("actor") String actor);

    List<Map<String,Object>> headerLock(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> headerRead(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> detailLines(@Param("space") String space,@Param("billId") UUID billId);

    int deleteLines(@Param("space") String space,@Param("billId") UUID billId);

    int insertLine(@Param("space") String space,@Param("billId") UUID billId,@Param("number") int number,
            @Param("externalLineId") String externalLineId,@Param("trackingRaw") String trackingRaw,
            @Param("trackingNormalized") String trackingNormalized,@Param("fee") String fee,
            @Param("kind") String kind,@Param("reference") String reference,@Param("grams") int grams,
            @Param("amountCents") int amountCents,@Param("page") Integer page,@Param("anchors") String anchors,
            @Param("note") String note);

    int confirmed(@Param("actor") String actor,@Param("input") UUID input,@Param("space") String space,
            @Param("id") UUID id);

    List<Map<String,Object>> sourceDocument(@Param("space") String space,@Param("id") UUID id);

    int event(@Param("actor") String actor,@Param("action") String action,
            @Param("resourceId") String resourceId,@Param("detail") String detail,@Param("space") String space);
}
