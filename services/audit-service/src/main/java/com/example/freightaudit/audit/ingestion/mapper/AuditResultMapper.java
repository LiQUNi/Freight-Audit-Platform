package com.example.freightaudit.audit.ingestion.mapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 复算结果写入（P4-C，J0509–J0510、J0628–J0631、J0643–J0645）。
 * 单行 upsert 与多行 `<foreach>` 批量保持原 `on conflict` 覆盖语义；批量失败随调用方事务整域回滚。
 */
public interface AuditResultMapper {
    int saveResult(@Param("run") UUID run,@Param("tracking") String tracking,@Param("currency") String currency,
            @Param("status") String status,@Param("recoverable") BigDecimal recoverable,@Param("body") String body);

    void saveResults(@Param("rows") List<Map<String,Object>> rows);

    int expected(@Param("id") UUID id,@Param("space") String space,@Param("run") UUID run,@Param("revision") UUID revision,
            @Param("tariff") UUID tariff,@Param("fee") String fee,@Param("amount") BigDecimal amount,
            @Param("formula") String formula);

    int assessment(@Param("id") UUID id,@Param("space") String space,@Param("run") UUID run,
            @Param("expected") UUID expected,@Param("charge") UUID charge,@Param("calculation") String calculation,
            @Param("quality") String quality,@Param("conclusion") String conclusion,
            @Param("eligibility") String eligibility,@Param("currency") String currency,
            @Param("net") BigDecimal net,@Param("difference") BigDecimal difference);

    int finding(@Param("id") UUID id,@Param("space") String space,@Param("assessment") UUID assessment,
            @Param("code") String code,@Param("reason") String reason,@Param("evidence") String evidence);

    void batchExpected(@Param("rows") List<Map<String,Object>> rows);

    void batchAssessments(@Param("rows") List<Map<String,Object>> rows);

    void batchFindings(@Param("rows") List<Map<String,Object>> rows);
}
