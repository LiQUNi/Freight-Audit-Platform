package com.example.freightaudit.dispute.mapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-C：legacy 案件写路径（J0120–J0185），读模型仍由 CaseQueryMapper 提供。 */
public interface CaseWriteMapper {
    List<UUID> caseWriteEligibleRuns(@Param("space") String space,@Param("input") UUID input);

    List<Map<String,Object>> caseWriteEligible(@Param("space") String space,@Param("run") UUID run,
            @Param("input") UUID input,@Param("limit") int limit,@Param("offset") int offset);

    List<Map<String,Object>> caseWriteSource(@Param("space") String space,@Param("assessment") UUID assessment);

    int caseWriteInsertCase(@Param("id") UUID id,@Param("space") String space,@Param("currency") String currency,
            @Param("amount") BigDecimal amount,@Param("title") String title,@Param("actor") String actor,
            @Param("tracking") String tracking);

    int caseWriteInsertAllocation(@Param("id") UUID id,@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("differenceId") UUID differenceId,@Param("amount") BigDecimal amount);

    List<Map<String,Object>> caseWriteLockCase(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> caseWriteLockDifference(@Param("space") String space,@Param("id") UUID id);

    List<UUID> caseWriteLockLine(@Param("space") String space,@Param("line") UUID line);

    List<Map<String,Object>> caseWriteConfirmedDifferences(@Param("space") String space,@Param("line") UUID line,
            @Param("obligation") String obligation);

    int caseWriteConfirmedCount(@Param("space") String space,@Param("line") UUID line);

    int caseWriteInsertConfirmedDifference(@Param("id") UUID id,@Param("space") String space,@Param("line") UUID line,
            @Param("obligation") String obligation,@Param("currency") String currency,
            @Param("difference") BigDecimal difference,@Param("reason") String reason,
            @Param("assessment") UUID assessment,@Param("actor") String actor);

    List<Map<String,Object>> caseWriteConfirmedAmount(@Param("space") String space,@Param("differenceId") UUID differenceId);

    List<BigDecimal> caseWriteDifferenceUsed(@Param("space") String space,@Param("differenceId") UUID differenceId,
            @Param("exclude") UUID exclude);

    List<BigDecimal> caseWriteLineConfirmed(@Param("space") String space,@Param("line") UUID line);

    List<BigDecimal> caseWriteLineUsed(@Param("space") String space,@Param("line") UUID line,
            @Param("exclude") UUID exclude);

    int caseWritePendingAdjustments(@Param("space") String space,@Param("line") UUID line);

    List<BigDecimal> caseWritePaid(@Param("space") String space,@Param("caseId") UUID caseId);

    int caseWriteInsertEvent(@Param("actor") String actor,@Param("action") String action,
            @Param("resourceId") String resourceId,@Param("detail") String detail,@Param("space") String space);

    int caseWriteUpdateCaseAmountTitle(@Param("amount") BigDecimal amount,@Param("title") String title,
            @Param("space") String space,@Param("id") UUID id,@Param("version") long version);

    int caseWriteUpdateAllocationAmount(@Param("amount") BigDecimal amount,@Param("space") String space,
            @Param("allocationId") UUID allocationId);

    int caseWriteUpdateReturnedReason(@Param("reason") String reason,@Param("space") String space,
            @Param("id") UUID id);

    List<Map<String,Object>> caseWriteAllocationForUpdate(@Param("space") String space,@Param("caseId") UUID caseId);

    List<BigDecimal> caseWriteAllocatedSum(@Param("space") String space,@Param("caseId") UUID caseId);

    List<UUID> caseWriteCaseLines(@Param("space") String space,@Param("caseId") UUID caseId);

    int caseWriteSubmit(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id,
            @Param("version") long version,@Param("status") String status);

    int caseWriteReturn(@Param("reason") String reason,@Param("space") String space,@Param("id") UUID id,
            @Param("version") long version);

    int caseWriteApprove(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id,
            @Param("version") long version);

    int caseWriteWithdraw(@Param("reason") String reason,@Param("space") String space,@Param("id") UUID id,
            @Param("version") long version);

    int caseWriteRegisterAllocations(@Param("space") String space,@Param("caseId") UUID caseId);

    int caseWriteRegister(@Param("reference") String reference,@Param("space") String space,@Param("id") UUID id,
            @Param("version") long version);

    int caseWriteReleaseAllocations(@Param("space") String space,@Param("caseId") UUID caseId);

    int caseWriteCancel(@Param("reason") String reason,@Param("space") String space,@Param("id") UUID id,
            @Param("version") long version,@Param("status") String status);

    List<Map<String,Object>> caseWritePriorDecision(@Param("space") String space,@Param("caseId") UUID caseId);

    int caseWriteInsertDecision(@Param("caseId") UUID caseId,@Param("space") String space,
            @Param("reference") String reference,@Param("accepted") BigDecimal accepted,
            @Param("rejected") BigDecimal rejected,@Param("reason") String reason,@Param("actor") String actor);

    int caseWriteDecisionInProgress(@Param("space") String space,@Param("caseId") UUID caseId);

    List<Map<String,Object>> caseWriteLatestDecision(@Param("space") String space,@Param("caseId") UUID caseId);

    List<Map<String,Object>> caseWritePriorRefund(@Param("space") String space,@Param("reference") String reference);

    int caseWriteInsertRefund(@Param("id") UUID id,@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("reference") String reference,@Param("amount") BigDecimal amount,@Param("actor") String actor,
            @Param("note") String note);

    List<Map<String,Object>> caseWriteLockRefund(@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("entryId") UUID entryId);

    int caseWriteReversalCount(@Param("space") String space,@Param("entryId") UUID entryId);

    int caseWriteInsertReversal(@Param("id") UUID id,@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("reference") String reference,@Param("amount") BigDecimal amount,@Param("entryId") UUID entryId,
            @Param("actor") String actor,@Param("note") String note);

    int caseWriteReopen(@Param("reason") String reason,@Param("space") String space,@Param("id") UUID id);

    int caseWriteClose(@Param("reason") String reason,@Param("space") String space,@Param("id") UUID id,
            @Param("version") long version);
}
