package com.example.freightaudit.audit.contract.mapper;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 合同状态机与证据写入（P3-A）：行锁、状态 CAS、advisory lock、发布重叠检查与审计事件
 * 保持与原 JDBC 语句一致；事务边界仍由 {@code TenantTransactions} 管理。
 */
public interface ContractWriteMapper {
    List<Map<String,Object>> lock(@Param("space") String space,@Param("id") UUID id);

    String candidateId(@Param("space") String space,@Param("id") UUID id);

    int insertDraft(@Param("id") UUID id,@Param("space") String space,@Param("carrier") String carrier,
            @Param("contract") String contract,@Param("route") String route,@Param("service") String service,
            @Param("currency") String currency,@Param("from") LocalDate from,@Param("through") LocalDate through,
            @Param("divisor") int divisor,@Param("payload") String payload,@Param("author") String author,
            @Param("candidateId") UUID candidateId);

    int insertRevision(@Param("id") UUID id,@Param("space") String space,@Param("carrier") String carrier,
            @Param("contract") String contract,@Param("route") String route,@Param("service") String service,
            @Param("currency") String currency,@Param("from") LocalDate from,@Param("through") LocalDate through,
            @Param("divisor") int divisor,@Param("payload") String payload,@Param("author") String author,
            @Param("candidateId") UUID candidateId,@Param("revisionNo") int revisionNo,
            @Param("supersedesId") UUID supersedesId);

    int markRevised(@Param("space") String space,@Param("id") UUID id,@Param("status") String status);

    int submit(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id,
            @Param("status") String status);

    int approve(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id);

    int returnToDraft(@Param("actor") String actor,@Param("note") String note,@Param("space") String space,
            @Param("id") UUID id);

    Object lockTenant(@Param("space") String space);

    int publish(@Param("actor") String actor,@Param("id") UUID id,@Param("space") String space);

    int withdraw(@Param("actor") String actor,@Param("space") String space,@Param("id") UUID id);

    int countEvidence(@Param("space") String space,@Param("versionId") UUID versionId,
            @Param("terms") String terms);

    List<Map<String,Object>> reviewDetails(@Param("space") String space,@Param("versionId") UUID versionId);

    int insertReview(@Param("id") UUID id,@Param("space") String space,@Param("versionId") UUID versionId,
            @Param("candidateId") UUID candidateId,@Param("terms") String terms,
            @Param("sourceHash") String sourceHash,@Param("items") String items,
            @Param("reviewer") String reviewer,@Param("sourceKind") String sourceKind);

    List<Map<String,Object>> versionForReview(@Param("space") String space,@Param("version") UUID version,
            @Param("lock") boolean lock);

    int event(@Param("actor") String actor,@Param("action") String action,
            @Param("resourceId") String resourceId,@Param("detail") String detail,@Param("space") String space);
}
