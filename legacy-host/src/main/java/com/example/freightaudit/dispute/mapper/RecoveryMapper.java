package com.example.freightaudit.dispute.mapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** P6-C：legacy 兼容回款账本（J0120–J0185 回款/冲正/批量导入）。 */
public interface RecoveryMapper {
    List<Map<String,Object>> recoveryCases(@Param("space") String space);

    List<Map<String,Object>> recoveryEntries(@Param("space") String space);

    List<Map<String,Object>> recoveryTotals(@Param("space") String space);

    List<UUID> recoveryLockCase(@Param("space") String space,@Param("id") UUID id);

    List<Map<String,Object>> recoveryBalance(@Param("space") String space,@Param("id") UUID id);

    int recoveryReturnDraft(@Param("reason") String reason,@Param("id") UUID id,@Param("space") String space,
            @Param("version") long version);

    int recoveryInsertDecision(@Param("caseId") UUID caseId,@Param("space") String space,
            @Param("reference") String reference,@Param("accepted") BigDecimal accepted,
            @Param("rejected") BigDecimal rejected,@Param("reason") String reason,@Param("actor") String actor);

    List<Map<String,Object>> recoveryPriorRefund(@Param("space") String space,@Param("reference") String reference);

    List<UUID> recoveryLockEntry(@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("entry") UUID entry,@Param("amount") BigDecimal amount);

    int recoveryInsertRefund(@Param("id") UUID id,@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("reference") String reference,@Param("amount") BigDecimal amount,@Param("reverse") UUID reverse,
            @Param("actor") String actor,@Param("note") String note);

    int recoveryEvent(@Param("actor") String actor,@Param("action") String action,
            @Param("resourceId") String resourceId,@Param("detail") String detail,@Param("space") String space);
}
