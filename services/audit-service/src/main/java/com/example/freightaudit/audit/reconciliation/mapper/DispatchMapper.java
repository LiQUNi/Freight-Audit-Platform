package com.example.freightaudit.audit.reconciliation.mapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;

/**
 * 复算调度意图（P4-A，J0646–J0653）：容量短锁、既有调度幂等、generation 单调 INSERT。
 * `reconciliation_outbox` 行由数据库触发器 `dispatch_outbox` 在同一事务内创建，Java 侧不重复写。
 */
public interface DispatchMapper {
    List<Map<String,Object>> existing(@Param("space") String space,@Param("run") UUID run);

    Boolean transportDead(@Param("space") String space,@Param("dispatch") Object dispatch);

    /** 函数内部 lock_timeout='500ms' + for update nowait，锁冲突以 P0207 失败。 */
    Object lockCapacity(@Param("space") String space);

    long readyCount(@Param("space") String space);

    int insertDispatch(@Param("space") String space,@Param("id") UUID id,@Param("run") UUID run,
            @Param("actor") String actor,@Param("role") String role,@Param("kind") String kind);

    int queueRun(@Param("space") String space,@Param("run") UUID run);

    /* ---------- 领取（P4-B，J0654–J0655） ---------- */

    /** 全局/租户调度占用的短事务互斥领取；函数内部 advisory lock 与 skip locked。 */
    Map<String,Object> claim(@Param("owner") String owner);

    /** 领取者复核：仅在自己仍持有未过期 claim 时返回 run 与输入。 */
    Map<String,Object> claimed(@Param("space") String space,@Param("id") UUID id,@Param("owner") String owner);
}
