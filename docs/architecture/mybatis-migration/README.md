# MyBatis 持久层统一：实施文档入口

状态：**P0–P6 全部完成并 PASSED（2026-12-29）**。实施分支 `v3/mybatis-migration`，base main `96f9e712549281a960b35e5a1d3af5ff040568db`。业务读写已由各服务自有 MyBatis Mapper 承担，Spring JDBC 仅保留在批准的基础设施白名单内。阶段状态、批次证据与逐批提交 SHA 以 [迁移台账](ledger.md) 为唯一状态源；未验项 A1–A6 按用户 2026-12-29 决定标注 **ACCEPTED**，仅表示按现状收口，不等于已验证。本目录只描述持久层迁移，不改变 V3 阶段结论、业务不变量与既有验收口径。

## 目标及阅读顺序

业务持久层统一为 MyBatis；保留 Spring 事务连接和 PostgreSQL 原生能力，不消灭 JDBC driver/连接池/Flyway/Spring Batch 或必要低层适配；其保留范围已在 [决策清单](decisions.md) 冻结为白名单。先读 [AGENTS](../../../AGENTS.md)、[V3 入口](../../v3/README.md)、[V3 不变量](../../v3/invariants.md)、[服务契约](../../v3/service-contracts.md) 与 [V3 验证规范](../../v3/validation.md)，再读 [00 源码审计](00-current-state.md)、[01 SQL 清单](01-jdbc-inventory.md)、[02 架构](02-mybatis-target-architecture.md)、[03 原路线](03-migration-roadmap.md)、[04 测试及基准](04-test-and-benchmark.md)、[05 风险](05-risk-register.md)。

配套文档为 [阶段及批次归属](06-jdbc-allocation.md)、[执行门禁](execution-rules.md)、[决策清单](decisions.md)、[迁移台账](ledger.md) 与 [交接](handoff/planning.md)。**阶段调度以 P0–P6 为准；M00–M08 保留为先前技术路线及来源，非另一套独立执行任务。** 01 的 J ID 是可定位源码的审计编号，其运行可达性由 P0 及各批实测核验。冲突按现 AGENTS 和 V3 生效契约处理，不得修改旧规范来消除门禁。

## 实施结果

| 项目 | 结果 |
| --- | --- |
| J ID 归属 | 923 条原 JDBC 位置全部归属批次并完成迁移或进入批准白名单，无遗漏批次 |
| Mapper 规模 | legacy-host 402 条语句、audit-service 258 条语句（短名全局唯一，除 P2–P5 既有跨命名空间约定外无新增重名） |
| 业务类 JDBC 残留 | 0；仅余白名单（运行期库守卫/开通、各服务 `TenantDataSource`、`DatabaseRoleCheck`、MyBatis 工厂配置与 JDBC 类型处理器等） |
| 最终离线回归 | 根 reactor `clean verify` 7/7 模块 SUCCESS，合计 425 运行、0 失败、0 错误、12 跳过（性能守卫等既有跳过项） |
| 隔离实例复验 | P6-F 普通账号全链路 11/11、页面错误 0、五库真实落库；停容器未删卷 |
| 未验项 | A1–A6（性能全量口径、真实 MQ/Batch 运行期、升级回退演练、500 票吞吐、T05 嵌套换租户、跨服务同栈端到端正式登记）标注 ACCEPTED，见 [台账](ledger.md#未验项收口2026-12-29-用户决定按现状-accepted) |

保留的关键语义：金额 BigDecimal 与两位小数、差额占用与核销余额、分权禁止自审、版本 CAS、`for update`/`skip locked`/`returning`、500 票分块与 checkpoint 原子提交、租约与 fencing、RLS 与同租户复合关联、RabbitMQ outbox 幂等、Redis 配额 fail-closed；无表结构、迁移脚本、RLS policy、函数或 HTTP 契约变更。

## 阶段一览（实际状态）

| 阶段 | 依赖 | 技术路线 M 对应 | 实际状态 | 文档 |
| --- | --- | --- | --- | --- |
| P0 基线冻结 | 用户明确授权 | M00 | PASSED（性能 P01–P06 未验，ACCEPTED） | [Intent](phases/P0-baseline/intent.md) / [Spec](phases/P0-baseline/spec.md) / [Plan](phases/P0-baseline/plan.md) / 工作卡 [A](work-cards/P0-A.md) [B](work-cards/P0-B.md) [C](work-cards/P0-C.md) |
| P1 事务/RLS | P0 PASSED | M01 | PASSED（T05 复核未执行，ACCEPTED） | [Intent](phases/P1-infrastructure/intent.md) / [Spec](phases/P1-infrastructure/spec.md) / [Plan](phases/P1-infrastructure/plan.md) / 工作卡 [A](work-cards/P1-A.md) [B](work-cards/P1-B.md) [C](work-cards/P1-C.md) |
| P2 查询/身份/文档 | P1 PASSED | M02+M03（现行服务） | PASSED | [Intent](phases/P2-basic-persistence/intent.md) / [Spec](phases/P2-basic-persistence/spec.md) / [Plan](phases/P2-basic-persistence/plan.md) / 工作卡 [A](work-cards/P2-A.md) [B](work-cards/P2-B.md) [C](work-cards/P2-C.md) [D](work-cards/P2-D.md) |
| P3 收费事实/合同 | P2 PASSED | M04 | PASSED（性能全量口径 ACCEPTED） | [Intent](phases/P3-source-facts/intent.md) / [Spec](phases/P3-source-facts/spec.md) / [Plan](phases/P3-source-facts/plan.md) / 工作卡 [A](work-cards/P3-A.md) [B](work-cards/P3-B.md) [C](work-cards/P3-C.md) |
| P4 异步复算/Outbox | P3 PASSED | M05 | PASSED（MQ 运行期/回退演练/500 票压测 ACCEPTED） | [Intent](phases/P4-reconciliation/intent.md) / [Spec](phases/P4-reconciliation/spec.md) / [Plan](phases/P4-reconciliation/plan.md) / 工作卡 [A](work-cards/P4-A.md)–[F](work-cards/P4-F.md) |
| P5 索赔/核销 | P4 PASSED | M06 | PASSED（跨服务同栈端到端 ACCEPTED，浏览器项已由 P6-F 闭合） | [Intent](phases/P5-financial/intent.md) / [Spec](phases/P5-financial/spec.md) / [Plan](phases/P5-financial/plan.md) / 工作卡 [A](work-cards/P5-A.md)–[E](work-cards/P5-E.md) |
| P6 Legacy/交付 | P5 PASSED | M07+M08（含 legacy 业务读） | PASSED（P6-A～P6-F 全部完成） | [Intent](phases/P6-delivery/intent.md) / [Spec](phases/P6-delivery/spec.md) / [Plan](phases/P6-delivery/plan.md) / 工作卡 [A](work-cards/P6-A.md)–[F](work-cards/P6-F.md) |

规划为 7 个阶段、29 个批次；实际执行为 30 个批次（P6-F 为授权后新增的隔离实例浏览器复验批次）。P1 负责跨模块基础设施审查，P6 处理 legacy-host 业务查询；保留 MyBatis 现有只读 Mapper，非重建。一个阶段内的子批可混合原 JDBC 与 MyBatis（同数据源、同事务）；未为后续阶段创建空 Mapper，共享方法未重复迁移。

## 当前停止点

P0–P6 已全部完成并收口，无待办批次。本地提交已按门禁逐文件完成，**未** push/merge/tag/release，未部署真实用户实例，未做真实外发与付费模型调用；用户 8086/8087 实例与在用库全程未触碰。原始证据在本地 `reports/v3-microservices/mybatis-migration/`（如需复核按台账路径取用，报告目录不入 Git）。

后续任何动作（推送、合并、发布、补测 A1–A6、真实实例升级）均需用户逐次明确授权；未获授权不得据此扩大范围或自动进入新阶段。仓库 roadmap 仅 P0–P6，不存在 P7 计划。
