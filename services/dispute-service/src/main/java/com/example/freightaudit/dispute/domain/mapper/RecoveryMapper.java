package com.example.freightaudit.dispute.domain.mapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/** LEGACY 兼容核销（P5-D）：余额视图、回执、到账/冲正与批量导入；资金事实仍由同一事务与唯一约束守恒。 */
public interface RecoveryMapper {
    List<Map<String,Object>> balancesCases(@Param("space") String space);

    List<Map<String,Object>> balancesEntries(@Param("space") String space);

    List<Map<String,Object>> balancesTotals(@Param("space") String space);

    int returnDraft(@Param("space") String space,@Param("caseId") UUID caseId,@Param("version") long version,
            @Param("reason") String reason);

    UUID lockCase(@Param("space") String space,@Param("caseId") UUID caseId);

    Map<String,Object> balanceRow(@Param("space") String space,@Param("caseId") UUID caseId);

    int insertDecision(@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("reference") String reference,@Param("accepted") BigDecimal accepted,
            @Param("rejected") BigDecimal rejected,@Param("reason") String reason,@Param("actor") String actor);

    List<Map<String,Object>> entryByReference(@Param("space") String space,@Param("reference") String reference);

    List<Map<String,Object>> originalEntry(@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("entryId") UUID entryId,@Param("amount") BigDecimal amount);

    int insertEntry(@Param("id") UUID id,@Param("space") String space,@Param("caseId") UUID caseId,
            @Param("reference") String reference,@Param("amount") BigDecimal amount,
            @Param("reversalOf") UUID reversalOf,@Param("actor") String actor,@Param("note") String note);
}
