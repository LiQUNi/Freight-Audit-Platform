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
}
