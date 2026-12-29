package com.example.freightaudit.audit.domain.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** 索赔准入读写（P5-A，J0477–J0497）；事务、租户与错误语义仍由 ClaimGuardRepository 决定。 */
public interface ClaimGuardMapper {
    int expireForObligation(@Param("space") String space,@Param("line") UUID line,
            @Param("obligation") String obligation);

    Map<String,Object> guardForLine(@Param("space") String space,@Param("line") UUID line,
            @Param("obligation") String obligation);

    Map<String,Object> lockGuardForLine(@Param("space") String space,@Param("line") UUID line,
            @Param("obligation") String obligation);

    int insertGuard(@Param("space") String space,@Param("line") UUID line,@Param("obligation") String obligation,
            @Param("claimKey") String claimKey,@Param("token") String token,@Param("version") long version,
            @Param("expires") java.time.OffsetDateTime expires);

    int reactivateGuard(@Param("space") String space,@Param("line") UUID line,@Param("obligation") String obligation,
            @Param("claimKey") String claimKey,@Param("token") String token,@Param("version") long version,
            @Param("expires") java.time.OffsetDateTime expires);

    Map<String,Object> guardByClaim(@Param("space") String space,@Param("claimKey") String claimKey);

    Map<String,Object> lockGuardByClaim(@Param("space") String space,@Param("claimKey") String claimKey);

    int bind(@Param("space") String space,@Param("claimKey") String claimKey,@Param("caseId") UUID caseId,
            @Param("allocationId") UUID allocationId);

    int release(@Param("space") String space,@Param("claimKey") String claimKey,@Param("reason") String reason);

    int expireClaim(@Param("space") String space,@Param("claimKey") String claimKey);

    Map<String,Object> sourceFor(@Param("space") String space,@Param("assessment") UUID assessment);

    Map<String,Object> assessmentSnapshot(@Param("space") String space,@Param("assessment") UUID assessment);

    Map<String,Object> resultSnapshot(@Param("space") String space,@Param("run") UUID run,
            @Param("tracking") String tracking);

    UUID latestCompletedRun(@Param("space") String space,@Param("input") UUID input);

    List<Map<String,Object>> eligibilityRows(@Param("space") String space,@Param("run") UUID run,
            @Param("input") UUID input,@Param("limit") int limit,@Param("offset") int offset);

    int pendingAdjustments(@Param("space") String space,@Param("line") UUID line);

    UUID lockLine(@Param("space") String space,@Param("line") UUID line);

    Long sourceVersion(@Param("space") String space,@Param("line") UUID line);
}
