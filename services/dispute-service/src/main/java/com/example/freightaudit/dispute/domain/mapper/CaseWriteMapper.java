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
}
