package com.example.freightaudit.dispute.domain.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 案件写入（P5-B 建案与补偿；P5-C/D 继续在此扩展）。
 * 事务、权限、金额校验与错误语义仍由 CaseRepository 决定。
 */
public interface CaseWriteMapper {
    int insertCase(@Param("id") UUID id,@Param("space") String space,@Param("currency") String currency,
            @Param("amount") java.math.BigDecimal amount,@Param("title") String title,@Param("actor") String actor,
            @Param("tracking") String tracking,@Param("digest") String digest);

    int insertAllocation(@Param("id") UUID id,@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("differenceId") UUID differenceId,@Param("amount") java.math.BigDecimal amount);

    int cancelDraft(@Param("space") String space,@Param("caseId") UUID caseId,@Param("reason") String reason);

    int releaseReservedAllocations(@Param("space") String space,@Param("caseId") UUID caseId);

    String caseStatus(@Param("space") String space,@Param("caseId") UUID caseId);

    List<Map<String,Object>> admissionBindings(@Param("space") String space,@Param("caseId") UUID caseId);

    /* ---------- P5-C 状态机 ---------- */

    Map<String,Object> lockCase(@Param("space") String space,@Param("caseId") UUID caseId);

    Map<String,Object> allocationForCase(@Param("space") String space,@Param("caseId") UUID caseId);

    java.math.BigDecimal allocatedSum(@Param("space") String space,@Param("caseId") UUID caseId);

    int updateDraft(@Param("space") String space,@Param("caseId") UUID caseId,@Param("version") long version,
            @Param("amount") java.math.BigDecimal amount,@Param("title") String title);

    int setAllocationAmount(@Param("space") String space,@Param("allocationId") UUID allocationId,
            @Param("amount") java.math.BigDecimal amount);

    int setReturnedReason(@Param("space") String space,@Param("caseId") UUID caseId,@Param("reason") String reason);

    int submitCase(@Param("space") String space,@Param("caseId") UUID caseId,@Param("version") long version,
            @Param("status") String status,@Param("actor") String actor);

    int returnCase(@Param("space") String space,@Param("caseId") UUID caseId,@Param("version") long version,
            @Param("reason") String reason);

    int approveCase(@Param("space") String space,@Param("caseId") UUID caseId,@Param("version") long version,
            @Param("actor") String actor);

    int reopenApproval(@Param("space") String space,@Param("caseId") UUID caseId,@Param("version") long version,
            @Param("reason") String reason);

    int registerAllocations(@Param("space") String space,@Param("caseId") UUID caseId);

    int registerCase(@Param("space") String space,@Param("caseId") UUID caseId,@Param("version") long version,
            @Param("reference") String reference);

    int cancelAllocations(@Param("space") String space,@Param("caseId") UUID caseId);

    int cancelCase(@Param("space") String space,@Param("caseId") UUID caseId,@Param("version") long version,
            @Param("reason") String reason,@Param("status") String status);

    List<String> liveClaimKeys(@Param("space") String space,@Param("caseId") UUID caseId);

    int closeCase(@Param("space") String space,@Param("caseId") UUID caseId,@Param("version") long version,
            @Param("reason") String reason);

    /* ---------- P5-D 回执、到账、冲正与差额 ---------- */

    List<Map<String,Object>> decisionByCase(@Param("space") String space,@Param("caseId") UUID caseId);

    int insertDecision(@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("reference") String reference,@Param("accepted") java.math.BigDecimal accepted,
            @Param("rejected") java.math.BigDecimal rejected,@Param("reason") String reason,
            @Param("actor") String actor);

    int markInProgress(@Param("space") String space,@Param("caseId") UUID caseId);

    List<Map<String,Object>> entryByReference(@Param("space") String space,@Param("reference") String reference);

    int insertEntry(@Param("id") UUID id,@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("reference") String reference,@Param("amount") java.math.BigDecimal amount,
            @Param("reversalOf") UUID reversalOf,@Param("actor") String actor,@Param("note") String note);

    java.math.BigDecimal paidSum(@Param("space") String space,@Param("caseId") UUID caseId);

    List<Map<String,Object>> lockEntry(@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("entryId") UUID entryId);

    int reversalCount(@Param("space") String space,@Param("entryId") UUID entryId);

    int reopenForReversal(@Param("space") String space,@Param("caseId") UUID caseId,@Param("reason") String reason);

    Map<String,Object> lockDifference(@Param("space") String space,@Param("differenceId") UUID differenceId);

    List<Map<String,Object>> differenceForObligation(@Param("space") String space,@Param("line") UUID line,
            @Param("obligation") String obligation);

    int differenceCountForLine(@Param("space") String space,@Param("line") UUID line);

    int insertDifference(@Param("id") UUID id,@Param("space") String space,@Param("line") UUID line,
            @Param("obligation") String obligation,@Param("currency") String currency,
            @Param("difference") java.math.BigDecimal difference,@Param("reason") String reason,
            @Param("assessmentId") UUID assessmentId,@Param("actor") String actor,
            @Param("chargeRevisionId") UUID chargeRevisionId,@Param("revision") Integer revision,
            @Param("feeCode") String feeCode,@Param("originalAmount") java.math.BigDecimal originalAmount,
            @Param("statementNumber") String statementNumber,@Param("externalLineId") String externalLineId,
            @Param("shipmentId") UUID shipmentId,@Param("trackingNormalized") String trackingNormalized,
            @Param("identityStatus") String identityStatus,@Param("sourceVersion") long sourceVersion,
            @Param("snapshotHash") String snapshotHash);

    java.math.BigDecimal differenceAmount(@Param("space") String space,@Param("differenceId") UUID differenceId);

    java.math.BigDecimal differenceUsed(@Param("space") String space,@Param("differenceId") UUID differenceId,
            @Param("exclude") UUID exclude);

    java.math.BigDecimal lineConfirmed(@Param("space") String space,@Param("line") UUID line);

    java.math.BigDecimal lineUsed(@Param("space") String space,@Param("line") UUID line,
            @Param("exclude") UUID exclude);
}
