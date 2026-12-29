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

    /* ---------- 领取与交接（P4-B，J0597–J0599） ---------- */

    /** 行锁读取 run 的租约/fencing 列；零行由调用者抛 EmptyResultDataAccessException。 */
    Map<String,Object> lockRun(@Param("space") String space,@Param("run") UUID run);

    /** 单语句 `update ... returning` 领取执行权：旧 token/owner/过期租约都不满足条件即 0 行。 */
    List<Map<String,Object>> claim(@Param("space") String space,@Param("run") UUID run,@Param("owner") String owner,
            @Param("leaseSeconds") int leaseSeconds,@Param("actor") String actor,@Param("role") String role,
            @Param("kind") String kind);

    /** 领取成功后把调度 claim 视野与本次 run 租约对齐（数据库函数，租户内校验）。 */
    Boolean alignDispatchClaim(@Param("run") UUID run,@Param("leaseSeconds") int leaseSeconds);

    /* ---------- 检查点（P4-C，J0600） ---------- */

    /** 检查点原子提交：token/owner/租约/单调 offset 全部满足才前进并续租。 */
    int commitChunk(@Param("space") String space,@Param("run") UUID run,@Param("token") long token,
            @Param("owner") String owner,@Param("offset") int offset,@Param("completed") int completed,
            @Param("leaseSeconds") int leaseSeconds);

    /* ---------- 终态、发布取消与恢复（P4-D，J0601–J0614） ---------- */

    int cancelConfirmed(@Param("space") String space,@Param("run") UUID run,@Param("token") long token,
            @Param("owner") String owner,@Param("message") String message);

    int failRun(@Param("space") String space,@Param("run") UUID run,@Param("token") long token,
            @Param("owner") String owner,@Param("reason") String reason);

    int rejectQueuedAuthorization(@Param("space") String space,@Param("run") UUID run,@Param("input") UUID input,
            @Param("actor") String actor);

    /** 完成条件包含冻结清单、单调检查点与运单总数校验；同时发布输入由 `publishInput` 同事务完成。 */
    int completeRun(@Param("space") String space,@Param("run") UUID run,@Param("token") long token,
            @Param("owner") String owner,@Param("input") UUID input,@Param("completed") int completed,
            @Param("statistics") String statistics);

    int publishInput(@Param("space") String space,@Param("input") UUID input,@Param("run") UUID run);

    Map<String,Object> lockRunState(@Param("space") String space,@Param("run") UUID run);

    int requestCancel(@Param("space") String space,@Param("run") UUID run);

    int markCancelled(@Param("space") String space,@Param("run") UUID run);

    String resultDigest(@Param("space") String space,@Param("run") UUID run);

    List<Map<String,Object>> openRuns();

    /** 过期租约的行锁读取（skip locked）；零行表示其他恢复者已接管。 */
    UUID lockExpiredRun(@Param("space") String space,@Param("run") UUID run);

    int cancelRequestedRun(@Param("space") String space,@Param("run") UUID run);

    int interruptRun(@Param("space") String space,@Param("run") UUID run);
}
