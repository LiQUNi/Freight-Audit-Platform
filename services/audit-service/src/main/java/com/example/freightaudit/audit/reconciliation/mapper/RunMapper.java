package com.example.freightaudit.audit.reconciliation.mapper;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 复算 run 生命周期与输入闭包（P4-A，J0504、J0587–J0596）。
 * 行锁（for update / skip locked）、`on conflict do nothing returning id`、CAS 行数与租约列语义
 * 与原 JDBC 完全一致；事务边界、租户上下文与 RLS 仍由调用者控制。
 */
public interface RunMapper {
    /** 租户校验读取；零行返回 null，由调用者抛 EmptyResultDataAccessException（原 404 语义）。 */
    UUID requireRun(@Param("space") String space,@Param("run") UUID run);

    UUID activeRun(@Param("space") String space,@Param("input") UUID input);

    UUID latestRun(@Param("space") String space,@Param("input") UUID input);

    int shipmentCount(@Param("space") String space,@Param("input") UUID input);

    /** 同 input 下其他未结束 run 的计数；用于拒绝并行复算。 */
    int conflictingActiveRuns(@Param("space") String space,@Param("input") UUID input,@Param("run") UUID run);

    /** 唯一 active run 约束下创建 QUEUED run；冲突时返回空列表。 */
    List<UUID> insertRun(@Param("id") UUID id,@Param("dataset") UUID dataset,
            @Param("ruleVersion") String ruleVersion,@Param("asOf") LocalDate asOf,@Param("actor") String actor,
            @Param("space") String space,@Param("input") UUID input,@Param("inputDigest") String inputDigest,
            @Param("implementation") String implementation,@Param("totalUnits") int totalUnits,
            @Param("requestActor") String requestActor,@Param("requestRole") String requestRole,
            @Param("requestKind") String requestKind);

    /** 输入行锁：创建与手工继续都先锁稳定 input 行，再锁 run。 */
    UUID lockInput(@Param("space") String space,@Param("input") UUID input);

    String manifest(@Param("space") String space,@Param("input") UUID input);

    Object lockManifest(@Param("space") String space,@Param("resources") String resources);

    int freezeManifest(@Param("space") String space,@Param("run") UUID run,@Param("manifest") String manifest);

    int duplicateChargeCount(@Param("space") String space,@Param("run") UUID run);

    List<Map<String,Object>> run(@Param("space") String space,@Param("run") UUID run);
}
