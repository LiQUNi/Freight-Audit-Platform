package com.example.freightaudit.dispute.domain.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** 索赔准入绑定（P5-B）：claimKey 至多建一案，attemptKey 幂等重试；PENDING/RELEASE_PENDING 由后台显式收敛。 */
public interface ClaimBindingMapper {
    Map<String,Object> byAttempt(@Param("space") String space,@Param("attemptKey") String attemptKey);

    Map<String,Object> byClaim(@Param("space") String space,@Param("claimKey") String claimKey);

    List<Map<String,Object>> byCase(@Param("space") String space,@Param("caseId") UUID caseId);

    int insertBinding(@Param("space") String space,@Param("claimKey") String claimKey,
            @Param("attemptKey") String attemptKey,@Param("caseId") UUID caseId,
            @Param("allocationId") UUID allocationId,@Param("sourceVersion") long sourceVersion,
            @Param("guardToken") String guardToken);

    int ensureWork(@Param("space") String space);

    int markBound(@Param("space") String space,@Param("claimKey") String claimKey);

    int markReleasePending(@Param("space") String space,@Param("claimKey") String claimKey,
            @Param("reason") String reason);

    int markReleased(@Param("space") String space,@Param("claimKey") String claimKey);

    int clearWork(@Param("space") String space);

    List<Map<String,Object>> pending(@Param("space") String space,@Param("state") String state,
            @Param("limit") int limit);

    List<String> spacesWithPending();
}
