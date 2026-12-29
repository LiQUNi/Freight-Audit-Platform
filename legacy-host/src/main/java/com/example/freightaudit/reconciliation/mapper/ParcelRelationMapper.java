package com.example.freightaudit.reconciliation.mapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-B：legacy 小包关系复算读写模型、run 生命周期与批量写入（J0346–J0410）。 */
public interface ParcelRelationMapper {
    /* published contracts */
    List<Map<String,Object>> relationContracts(@Param("space") String space);

    List<Map<String,Object>> relationPublished(@Param("space") String space,@Param("carrier") String carrier,
            @Param("contract") String contract);

    /* input list and detail */
    List<Map<String,Object>> relationInputs(@Param("space") String space);

    List<Map<String,Object>> relationInput(@Param("space") String space,@Param("input") UUID input);

    List<Map<String,Object>> relationUsedContractsByIds(@Param("space") String space,@Param("ids") List<String> ids);

    List<Map<String,Object>> relationUsedContractsByInput(@Param("space") String space,@Param("input") UUID input);

    List<String> relationUsedContractIds(@Param("space") String space,@Param("input") UUID input);

    List<Map<String,Object>> relationTotals(@Param("space") String space,@Param("input") UUID input,
            @Param("run") UUID run);

    List<Map<String,Object>> relationStoredTotals(@Param("space") String space,@Param("run") UUID run);

    List<Map<String,Object>> relationShipmentPage(@Param("space") String space,@Param("input") UUID input,
            @Param("limit") int limit,@Param("offset") int offset);

    List<Map<String,Object>> relationRatingPage(@Param("space") String space,@Param("input") UUID input,
            @Param("limit") int limit,@Param("offset") int offset);

    List<Map<String,Object>> relationRatingTariffs(@Param("space") String space,@Param("input") UUID input);

    List<Map<String,Object>> relationExpectedFor(@Param("space") String space,@Param("run") UUID run,
            @Param("revisions") List<UUID> revisions);

    List<Map<String,Object>> relationObligationCharges(@Param("space") String space,@Param("input") UUID input,
            @Param("shipments") List<UUID> shipments);

    List<Map<String,Object>> relationObligationChargesPage(@Param("space") String space,@Param("input") UUID input,
            @Param("limit") int limit,@Param("offset") int offset);

    List<Map<String,Object>> relationAssessmentsByExpected(@Param("space") String space,@Param("run") UUID run,
            @Param("revisions") List<UUID> revisions);

    List<Map<String,Object>> relationAssessmentsByCharge(@Param("space") String space,@Param("run") UUID run,
            @Param("charges") List<UUID> charges);

    List<Map<String,Object>> relationFindingsFor(@Param("space") String space,
            @Param("assessments") List<UUID> assessments);

    List<Map<String,Object>> relationAssessmentsForCharges(@Param("space") String space,@Param("run") UUID run,
            @Param("charges") List<UUID> charges);

    List<Map<String,Object>> relationUnmatchedCharges(@Param("space") String space,@Param("input") UUID input);

    /* adjustments, duplicates and recalculation */
    List<Map<String,Object>> relationAdjustmentsDirect(@Param("space") String space,
            @Param("shipments") List<UUID> shipments);

    List<Map<String,Object>> relationAdjustmentsPending(@Param("space") String space,
            @Param("shipments") List<UUID> shipments);

    List<Map<String,Object>> relationDuplicateReviews(@Param("space") String space,@Param("lines") List<UUID> lines);

    List<Map<String,Object>> relationAdjustment(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> relationResolveOriginal(@Param("space") String space,@Param("carrier") String carrier,
            @Param("statement") String statement,@Param("line") String line);

    List<Map<String,Object>> relationRevision(@Param("space") String space,@Param("revision") UUID revision);

    List<Map<String,Object>> relationRevisionRow(@Param("space") String space,@Param("line") UUID line);

    List<Map<String,Object>> relationLockAdjustment(@Param("space") String space,@Param("id") UUID id);

    List<UUID> relationLockChargeLine(@Param("space") String space,@Param("line") UUID line);

    List<BigDecimal> relationConfirmedNet(@Param("space") String space,@Param("line") UUID line);

    int relationConfirmAdjustment(@Param("targetRevision") UUID targetRevision,@Param("shipment") UUID shipment,
            @Param("reason") String reason,@Param("actor") String actor,@Param("space") String space,
            @Param("id") UUID id);

    int relationRejectAdjustment(@Param("reason") String reason,@Param("actor") String actor,
            @Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> relationOldRevision(@Param("space") String space,@Param("id") UUID id);

    int relationInsertRevision(@Param("id") UUID id,@Param("space") String space,@Param("line") UUID line,
            @Param("revision") int revision,@Param("shipment") UUID shipment,@Param("tracking") String tracking,
            @Param("fee") String fee,@Param("kind") String kind,@Param("currency") String currency,
            @Param("amount") BigDecimal amount,@Param("grams") BigDecimal grams,@Param("document") UUID document,
            @Param("anchor") String anchor,@Param("origin") String origin,@Param("confirmed") Boolean confirmed);

    int relationMovePendingAdjustments(@Param("newRevision") UUID newRevision,@Param("space") String space,
            @Param("oldRevision") UUID oldRevision);

    List<UUID> relationInputsForShipment(@Param("space") String space,@Param("shipments") List<UUID> shipments);

    List<Map<String,Object>> relationDuplicateCandidates(@Param("space") String space,@Param("shipment") UUID shipment,
            @Param("fee") String fee);

    List<Map<String,Object>> relationDuplicateReview(@Param("space") String space,@Param("line") UUID line);

    int relationInsertDuplicateReview(@Param("id") UUID id,@Param("space") String space,@Param("line") UUID line,
            @Param("canonical") UUID canonical,@Param("state") String state,@Param("reason") String reason,
            @Param("actor") String actor);

    /* import writes */
    List<UUID> relationDatasetId(@Param("space") String space,@Param("kind") String kind,@Param("sha") String sha);

    int relationInsertDataset(@Param("id") UUID id,@Param("name") String name,@Param("kind") String kind,
            @Param("sha") String sha,@Param("body") String body,@Param("actor") String actor,
            @Param("space") String space);

    List<UUID> relationInputForDataset(@Param("space") String space,@Param("dataset") UUID dataset);

    int relationInsertInput(@Param("id") UUID id,@Param("space") String space,@Param("dataset") UUID dataset,
            @Param("carrier") String carrier,@Param("contract") String contract,@Param("actor") String actor);

    List<UUID> relationLatestInput(@Param("space") String space,@Param("carrier") String carrier,
            @Param("contract") String contract);

    int relationCopyShipmentRevisions(@Param("space") String space,@Param("source") UUID source,
            @Param("target") UUID target);

    List<UUID> relationSourceDocument(@Param("space") String space,@Param("kind") String kind,@Param("sha") String sha);

    int relationInsertSourceDocument(@Param("id") UUID id,@Param("space") String space,@Param("kind") String kind,
            @Param("sha") String sha,@Param("media") String media,@Param("filename") String filename,
            @Param("size") long size,@Param("actor") String actor,@Param("content") byte[] content);

    List<UUID> relationActiveRun(@Param("space") String space,@Param("input") UUID input);

    List<UUID> relationLatestRun(@Param("space") String space,@Param("input") UUID input);

    int relationShipmentCount(@Param("space") String space,@Param("input") UUID input);

    List<UUID> relationStartRun(@Param("id") UUID id,@Param("dataset") UUID dataset,
            @Param("ruleVersion") String ruleVersion,@Param("asOf") LocalDate asOf,@Param("actor") String actor,
            @Param("space") String space,@Param("input") UUID input,@Param("inputDigest") String inputDigest,
            @Param("implementation") String implementation,@Param("totalUnits") int totalUnits,
            @Param("requestActor") String requestActor,@Param("requestRole") String requestRole,
            @Param("kind") String kind);

    List<UUID> relationLockInput(@Param("space") String space,@Param("input") UUID input);

    int relationSetInputManifest(@Param("manifest") String manifest,@Param("space") String space,
            @Param("run") UUID run);

    List<String> relationManifest(@Param("space") String space,@Param("input") UUID input);

    List<Map<String,Object>> relationLockResources(@Param("space") String space,@Param("resources") String resources);

    List<Map<String,Object>> relationRun(@Param("space") String space,@Param("run") UUID run);

    List<Map<String,Object>> relationLockRun(@Param("space") String space,@Param("run") UUID run);

    List<Map<String,Object>> relationClaim(@Param("owner") String owner,@Param("leaseSeconds") int leaseSeconds,
            @Param("actor") String actor,@Param("role") String role,@Param("requestedKind") String requestedKind,
            @Param("space") String space,@Param("run") UUID run);

    List<Boolean> relationAlignDispatchClaim(@Param("run") UUID run,@Param("leaseSeconds") int leaseSeconds);

    int relationCommitChunk(@Param("offset") int offset,@Param("completed") int completed,
            @Param("leaseSeconds") int leaseSeconds,@Param("space") String space,@Param("run") UUID run,
            @Param("token") long token,@Param("owner") String owner);

    int relationCancelConfirmed(@Param("message") String message,@Param("space") String space,@Param("run") UUID run,
            @Param("token") long token,@Param("owner") String owner);

    int relationFailRun(@Param("reason") String reason,@Param("space") String space,@Param("run") UUID run,
            @Param("token") long token,@Param("owner") String owner);

    int relationRejectQueued(@Param("space") String space,@Param("run") UUID run,@Param("input") UUID input,
            @Param("actor") String actor);

    int relationCompleteRun(@Param("completed") int completed,@Param("statistics") String statistics,
            @Param("space") String space,@Param("run") UUID run,@Param("token") long token,
            @Param("owner") String owner,@Param("input") UUID input);

    int relationPublishInput(@Param("run") UUID run,@Param("space") String space,@Param("input") UUID input);

    List<Map<String,Object>> relationCancelRunLock(@Param("space") String space,@Param("run") UUID run);

    int relationRequestCancel(@Param("space") String space,@Param("run") UUID run);

    int relationCancelRun(@Param("space") String space,@Param("run") UUID run);

    List<String> relationResultDigest(@Param("space") String space,@Param("run") UUID run);

    List<Map<String,Object>> relationOpenRuns();

    List<UUID> relationLockExpiredRun(@Param("space") String space,@Param("id") UUID id);

    int relationRecoverCancel(@Param("space") String space,@Param("id") UUID id);

    int relationRecoverInterrupted(@Param("space") String space,@Param("id") UUID id);

    List<UUID> relationFindShipment(@Param("space") String space,@Param("carrier") String carrier,
            @Param("normalized") String normalized);

    int relationInsertShipment(@Param("id") UUID id,@Param("space") String space,@Param("carrier") String carrier,
            @Param("normalized") String normalized);

    List<UUID> relationFindStatement(@Param("space") String space,@Param("carrier") String carrier,
            @Param("number") String number);

    int relationInsertStatement(@Param("id") UUID id,@Param("space") String space,@Param("carrier") String carrier,
            @Param("number") String number);

    List<UUID> relationFindChargeLine(@Param("space") String space,@Param("statement") UUID statement,
            @Param("externalLine") String externalLine);

    int relationInsertChargeLine(@Param("id") UUID id,@Param("space") String space,@Param("statement") UUID statement,
            @Param("externalLine") String externalLine);

    List<Map<String,Object>> relationLatestCharge(@Param("space") String space,@Param("line") UUID line);

    int relationInsertChargeRevision(@Param("id") UUID id,@Param("space") String space,@Param("line") UUID line,
            @Param("revision") int revision,@Param("shipment") UUID shipment,@Param("tracking") String tracking,
            @Param("fee") String fee,@Param("kind") String kind,@Param("currency") String currency,
            @Param("amount") BigDecimal amount,@Param("document") UUID document,@Param("anchor") String anchor);

    int relationInsertInputCharge(@Param("space") String space,@Param("input") UUID input,@Param("charge") UUID charge);

    int relationInsertPendingAdjustment(@Param("id") UUID id,@Param("space") String space,@Param("source") UUID source,
            @Param("kind") String kind,@Param("shipment") UUID shipment,@Param("currency") String currency,
            @Param("reason") String reason,@Param("referenceStatement") String referenceStatement,
            @Param("referenceLine") String referenceLine);

    int relationInsertExpected(@Param("id") UUID id,@Param("space") String space,@Param("run") UUID run,
            @Param("revision") UUID revision,@Param("tariff") UUID tariff,@Param("fee") String fee,
            @Param("amount") BigDecimal amount,@Param("formula") String formula);

    int relationInsertAssessment(@Param("id") UUID id,@Param("space") String space,@Param("run") UUID run,
            @Param("expected") UUID expected,@Param("charge") UUID charge,@Param("calculation") String calculation,
            @Param("quality") String quality,@Param("conclusion") String conclusion,
            @Param("eligibility") String eligibility,@Param("currency") String currency,
            @Param("net") BigDecimal net,@Param("difference") BigDecimal difference);

    int relationInsertFinding(@Param("id") UUID id,@Param("space") String space,@Param("assessment") UUID assessment,
            @Param("code") String code,@Param("reason") String reason,@Param("evidence") String evidence);

    int relationEvent(@Param("actor") String actor,@Param("action") String action,@Param("resource") String resource,
            @Param("detail") String detail,@Param("space") String space);

    /* batched writes */
    List<Map<String,Object>> relationShipmentIds(@Param("space") String space,@Param("carrier") String carrier,
            @Param("values") Collection<String> values);

    int relationInsertShipments(@Param("rows") List<Map<String,Object>> rows);

    int relationInsertShipmentRevisions(@Param("rows") List<Map<String,Object>> rows);

    List<Map<String,Object>> relationStatementIds(@Param("space") String space,@Param("carrier") String carrier,
            @Param("values") Collection<String> values);

    int relationInsertStatements(@Param("rows") List<Map<String,Object>> rows);

    List<Map<String,Object>> relationChargeLineIds(@Param("space") String space,
            @Param("pairs") List<Map<String,Object>> pairs);

    int relationInsertChargeLines(@Param("rows") List<Map<String,Object>> rows);

    List<Map<String,Object>> relationLatestCharges(@Param("space") String space,
            @Param("lines") Collection<UUID> lines);

    int relationInsertChargeRevisions(@Param("rows") List<Map<String,Object>> rows);

    int relationInsertInputCharges(@Param("rows") List<Map<String,Object>> rows);

    int relationInsertPendingAdjustments(@Param("rows") List<Map<String,Object>> rows);

    int relationInsertExpectedBatch(@Param("rows") List<Map<String,Object>> rows);

    int relationInsertAssessments(@Param("rows") List<Map<String,Object>> rows);

    int relationInsertFindings(@Param("rows") List<Map<String,Object>> rows);
}
