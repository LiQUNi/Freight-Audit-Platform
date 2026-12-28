# MyBatis 持久层统一：实施文档入口

状态：**仅规划完成；P0–P6 全部 NOT_STARTED，未获实施授权。** 日期 2026-12-29。当前 main HEAD 96f9e712549281a960b35e5a1d3af5ff040568db，原六份审计仍有效为该源码基线的静态证据；本次不重新实测、不把已完成 V3 状态更改成新迁移状态。

## 目标及阅读顺序

业务持久层统一为 MyBatis；保留 Spring 事务连接和 PostgreSQL 原生能力，不消灭 JDBC driver/连接池/Flyway/Spring Batch 或必要低层适配；其保留范围需明确确认。先读 [AGENTS](../../../AGENTS.md)、[V3 入口](../../v3/README.md)、[V3 不变量](../../v3/invariants.md)、[服务契约](../../v3/service-contracts.md) 与 [V3 验证规范](../../v3/validation.md)，再读 [00 源码审计](00-current-state.md)、[01 SQL 清单](01-jdbc-inventory.md)、[02 架构](02-mybatis-target-architecture.md)、[03 原路线](03-migration-roadmap.md)、[04 测试及基准](04-test-and-benchmark.md)、[05 风险](05-risk-register.md)。

本次新增 [阶段及批次归属](06-jdbc-allocation.md)、[执行门禁](execution-rules.md)、[决策清单](decisions.md)、[迁移台账](ledger.md) 和 [交接](handoff/planning.md)。**阶段调度以 P0–P6 为准；M00–M08 保留为先前技术路线及来源，非另一套独立执行任务。** 01 的 J ID 是可定位源码的审计编号，P0 必须核验运行可达性后才生效为本次实施计划。冲突按现 AGENTS 和 V3 生效契约处理，不得修改旧规范来消除门禁。

| 阶段 | 依赖 | 技术路线 M 对应 | 风险 | Intent | Spec | Plan |
|---|---|---|---|---|---|---|
| P0 基线冻结 | 用户明确授权 | M00 | 高 | [目标](phases/P0-baseline/intent.md) | [验收](phases/P0-baseline/spec.md) | [批次](phases/P0-baseline/plan.md) |
| P1 事务/RLS | P0 PASS | M01 | 极高 | [目标](phases/P1-infrastructure/intent.md) | [验收](phases/P1-infrastructure/spec.md) | [批次](phases/P1-infrastructure/plan.md) |
| P2 查询/身份/文档 | P1 PASS | M02+M03（现行服务） | 中高 | [目标](phases/P2-basic-persistence/intent.md) | [验收](phases/P2-basic-persistence/spec.md) | [批次](phases/P2-basic-persistence/plan.md) |
| P3 收费事实/合同 | P2 PASS | M04 | 高 | [目标](phases/P3-source-facts/intent.md) | [验收](phases/P3-source-facts/spec.md) | [批次](phases/P3-source-facts/plan.md) |
| P4 异步复算/Outbox | P3 PASS | M05 | 极高 | [目标](phases/P4-reconciliation/intent.md) | [验收](phases/P4-reconciliation/spec.md) | [批次](phases/P4-reconciliation/plan.md) |
| P5 索赔/核销 | P4 PASS | M06 | 极高 | [目标](phases/P5-financial/intent.md) | [验收](phases/P5-financial/spec.md) | [批次](phases/P5-financial/plan.md) |
| P6 Legacy/交付 | P5 PASS | M07+M08（含 legacy 业务读） | 高 | [目标](phases/P6-delivery/intent.md) | [验收](phases/P6-delivery/spec.md) | [批次](phases/P6-delivery/plan.md) |

共 7 个正式阶段（含前置）、29 个计划小批次。P1 负责跨模块基础设施审查，P6 处理 legacy-host 业务查询；保留 MyBatis 现有只读 Mapper，非重建。一个阶段内的子批可混合原 JDBC 与 MyBatis（同数据源、同事务）；不为后续阶段创建空 Mapper，不把共享方法重复迁移。

## 当前停止点

用户本轮同意生成阶段文档，不是批准 P0 测试或实施 P1。下一步可明确授权“执行 P0”（仅本阶段及必要前置）；未授权不能运行任何业务环境/测试或自动提交。若 P0 环境或决策未定，记录 BLOCKED 而不跳过。
