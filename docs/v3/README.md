# V3 微服务演进入口

本包定义从当前 Java 运费审核单应用向四业务服务演进的方案。**V3-00～V3-06 已按授权完成并 PASSED；V3-06 停点=授权终点（未 push/部署/外发）。** 实时状态只在 [ledger](ledger.md) 维护；新增授权与批次结果以台账为准。最终交付见 [V3-06-D 最终报告](evidence/V3-06-D-report.md) 与 [V3-06 交接](handoff/V3-06.md)。

## 阅读顺序

1. 根 [AGENTS.md](../../AGENTS.md)：权限、冲突处理、Git 和安全边界。
2. [台账](ledger.md)：授权、当前批次、真实证据和接续动作。
3. [总路线](roadmap.md)、[现状基线](baseline.md)、[整体架构](architecture.md)。
4. [不变量](invariants.md)、[服务契约](service-contracts.md)、[数据权威](data-ownership.md)、[内部契约目录](contracts/README.md)、[迁移与回退](migration.md)、[验证与 Git](validation.md)、[验收索引](test-matrix.md)。
5. 当前阶段 intent → spec → plan、关联 [决策](decisions/README.md) 与 [实际交接](handoff/README.md)。

## 文档职责

| 文件 | 定义 | 不负责 |
|---|---|---|
| intent | 业务问题、拆分理由、收益假设、非目标与代价 | 运行状态、承诺实测收益 |
| spec | 可验证行为、数据权威、契约、失败语义与具名断言 | 逐条执行日志 |
| plan | 按依赖排序的可验收小批次、文件范围、证据与停点 | 更改 spec 来迎合实现 |
| roadmap | 阶段顺序、前置与最终范围 | 开发授权、实时成绩 |
| ledger | 唯一执行状态和证据/commit 索引 | 重新定义业务规则 |
| decisions | 跨阶段选择、替代关系及尚未解除的决策门 | 把建议写成用户已批准 |

## 阶段入口

| 阶段 | Intent | Spec | Plan |
|---|---|---|---|
| V3-00 基线 | [为什么](phases/V3-00-baseline/intent.md) | [验收](phases/V3-00-baseline/spec.md) | [步骤](phases/V3-00-baseline/plan.md) |
| V3-01 边界准备 | [为什么](phases/V3-01-boundaries/intent.md) | [验收](phases/V3-01-boundaries/spec.md) | [步骤](phases/V3-01-boundaries/plan.md) |
| V3-02 文档服务 | [为什么](phases/V3-02-document/intent.md) | [验收](phases/V3-02-document/spec.md) | [步骤](phases/V3-02-document/plan.md) |
| V3-03 身份组织 | [为什么](phases/V3-03-identity/intent.md) | [验收](phases/V3-03-identity/spec.md) | [步骤](phases/V3-03-identity/plan.md) |
| V3-04 核验服务 | [为什么](phases/V3-04-audit/intent.md) | [验收](phases/V3-04-audit/spec.md) | [步骤](phases/V3-04-audit/plan.md) |
| V3-05 争议追偿 | [为什么](phases/V3-05-dispute/intent.md) | [验收](phases/V3-05-dispute/spec.md) | [步骤](phases/V3-05-dispute/plan.md) |
| V3-06 最终交付 | [为什么](phases/V3-06-delivery/intent.md) | [验收](phases/V3-06-delivery/spec.md) | [步骤](phases/V3-06-delivery/plan.md) |

## 历史与当前事实

历史 V3-M0～M6、`reports/v3/`、`Start-V3Preview.ps1` 不属于本次微服务升级。新批次固定使用 V3-00～V3-06，新运行证据放 `reports/v3-microservices/`，不重用旧证据路径。

V2 的 S04 已有历史报告；本轮仅阅读相关源码和报告，没有重新运行测试或确认在线状态。当前事实见 [baseline](baseline.md)，历史限制不能被新架构图消除。新 Agent 不因本包存在而自动实施 V3-00；先取得阶段授权。

## V3 阶段改动总览

| 阶段 | 主要改动 |
|---|---|
| V3-00 基线 | 冻结版本/迁移/契约/性能与历史证据口径，建立 V3 文档、不变量与验证门禁。 |
| V3-01 边界准备 | 在过渡单体内引入业务边界端口与本地适配、租户/事务/权限基线及边界测试，为拆服务做准备。 |
| V3-02 文档服务 | 建立 `document-service` 与独立迁移 V1～V4，承接原件、解析/OCR 任务、候选与事件发布；宿主经契约/outbox-inbox 过渡，原件默认保留 PostgreSQL。 |
| V3-03 身份组织 | 建立 `identity-service` 独立库与迁移，落地服务端认证、会话/CSRF、角色分权、撤权、租户与组织授权，各服务独立鉴权。 |
| V3-04 核验服务 | 建立 `audit-service` 独立库与迁移，承接费率/合同/收费/复算/批次；默认远程与本地回退、503 零回退、Rabbit 任务、幂等与发布/取消不变量。 |
| V3-05 争议追偿 | 建立 `dispute-service`（9 表 + `recovery_balance` 视图 + FORCE RLS），成为案件/差额/到账/冲正/结案/回款的唯一写者；完成迁移、15 项对账、单写撤权、并发与回退验证。 |
| V3-06 最终交付 | 补齐 Compose/IDEA/合成数据/OCR 资产与普通账号浏览器全链；完成迁移恢复、故障矩阵、可观测/权限、N-1 兼容、单体与四服务性能资源对照及最终复核交接；修复交付期暴露的远程费率清单、audit multipart/JDBC 批处理/预编译计划/V5 性能索引、可配置超时等问题。 |

各阶段验收、证据与已知限制见 [ledger](ledger.md)、[最终报告](evidence/V3-06-D-report.md) 与 [V3-06 交接](handoff/V3-06.md)。
