package com.example.freightaudit.dispute.domain.mapper;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** LEGACY 案件（P5-C）：open 幂等、草稿 CAS、登记指纹冲突即拒绝；旧审批语义与指纹来源不变。 */
public interface LegacyCaseMapper {
    int openCase(@Param("id") UUID id,@Param("space") String space,@Param("run") UUID run,
            @Param("tracking") String tracking,@Param("amount") BigDecimal amount,
            @Param("currency") String currency,@Param("digest") String digest);

    Map<String,Object> byRunTracking(@Param("space") String space,@Param("run") UUID run,
            @Param("tracking") String tracking);

    Map<String,Object> lockCase(@Param("space") String space,@Param("caseId") UUID caseId);

    int editDraft(@Param("space") String space,@Param("caseId") UUID caseId,@Param("version") long version,
            @Param("draft") String draft,@Param("actor") String actor);

    int insertRegistration(@Param("space") String space,@Param("fingerprint") String fingerprint,
            @Param("caseId") UUID caseId);

    int markSent(@Param("space") String space,@Param("caseId") UUID caseId,@Param("actor") String actor);

    Map<String,Object> letterData(@Param("space") String space,@Param("caseId") UUID caseId);
}
