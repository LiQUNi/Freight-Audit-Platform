# 技术升级执行台账（唯一状态源）

初始化：本包仅规划，所有批次尚未开发、未运行测试、未提交 Git。上传源码锚点仅供比对：8f8753091105ca6db68213b3e232cd079d940c7d。当前真实 HEAD/分支/工作区：`main` @ `8f8753091105ca6db68213b3e232cd079d940c7d`，仅未跟踪 `v2_plan/`。当前授权：S00+S01（MyBatis）；不含 MQ/Redis。原 R4 状态仍以原 docs/13 第12节为准。

| 批次 | 状态 | Base/实现 commit | 证据索引 | 阻塞/下一步 |
|---|---|---|---|---|
| S00 | PASSED | base `8f87530`；文档 commit 见执行记录 | `reports/tech-upgrade/S00/20261217-053500/`（summary.md、test-results/baseline-verify.log、api/api-baseline.json、db/sql-baseline.log） | 完成；下一步 S01-A0 |
| S01-A0 | IN_PROGRESS | base `8f87530` | — | 兼容版本与混合持久层 |
| S01-A1 | NOT_STARTED | — | — | A0 后 |
| S01-A2 | NOT_STARTED | — | — | A1 后 |
| S01-B | NOT_STARTED | — | — | A2 后 |
| S01-C | NOT_STARTED | — | — | B 后 |
| S02-A | NOT_STARTED | — | — | S01 收口、另行授权、输入互斥策略确认 |
| S02-B | NOT_STARTED | — | — | A 后 |
| S02-C | NOT_STARTED | — | — | B 后 |
| S02-D | NOT_STARTED | — | — | C 后 |
| S03-A | NOT_STARTED | — | — | S02 收口、另行授权 |
| S03-B | NOT_STARTED | — | — | 缓存 GO |
| S03-C | NOT_STARTED | — | — | 共享额度 GO |
| S03-D | NOT_STARTED | — | — | B/C 收口 |
| S04 | NOT_STARTED | — | — | S03 收口、另行授权 |

## 当前工作卡（开工时从 templates/01 填入，仅一个）

### S01-A0 · 租户安全混合持久层
- 批次 / 授权 / UTC：S01-A0 / 用户明确授权 S00+S01 / 2026-12-17T06:20Z
- base HEAD / branch / dirty：`8f87530` / `main` / 仅未跟踪 `v2_plan/`，不 stash/reset
- 上一批交接与证据：S00 `reports/tech-upgrade/S00/20261217-053500/`（93 项 0 失败 0 错误 7 跳过；API/SQL 基线；JAR `D88F3BB6…062D`）
- 业务入口：`CaseRepository.cases/detail`、`ContractRepository.list`（只读）→ MyBatis；写路径、锁、复算、eligible 全部保留 Spring JDBC
- 目标：引入与 Boot 4.1.3 正式兼容的 MyBatis，Mapper 仅 SELECT、无二级缓存、STATEMENT 一级缓存；事务/连接与 `TenantDataSource`+`TenantTransactions` 一致；不新增业务 DataSource、不改迁移
- 允许改动：`pom.xml`、`application.properties`、新的 `MyBatis*Configuration`、测试装配；不迁移业务查询
- 禁止：MQ/Redis、状态机/金额/权限、迁移 V1–V34、`RuntimeDatabaseGuard`、全项目格式化
- 测试 ID：MB-00～MB-06（真实 PG16、runtime role、实际 Bean）
- 退出门禁：定向 + 全量离线 + 相关普通账号浏览器；commit `build(mybatis): configure tenant-safe mixed persistence`


## 验收矩阵状态
09-test-matrix.md 为规格，不写执行状态。每批在报告中逐项记录 ID、PASS/FAIL/BLOCKED/N/A、证据、原因；台账只保存索引及汇总。任何 N/A 必须说明为何不适用，不得用于绕过关键项。

## 历史必须保留的风险/未验项（来源为原文档，不是本次测量）
- R4-06-04 含库单批 10万票/10万收费行 113.8s，≤60s未达。
- 历史 93 离线测试 0失败0错误7跳过；11组普通账号浏览器；29验收28通过。新基线需要核查实测。
- LIVE 30份无授权未执行、IDEA GUI 操作未完成；冻结留出 OCR 3份全字段失败不改标准。
- 历史简历 70,108 请求/P95 266.2ms 需原始报告方可重新核实。

## 追加执行记录（不得覆盖历史）
每条：UTC 时间 / 批次 / 状态变化 / 真实 HEAD / tested tree / 命令与报告路径 / 失败与修复 / 下一条可执行动作。

- 2026-12-17T05:26Z～06:20Z / S00 / NOT_STARTED→PASSED / HEAD `8f87530` / tested tree=HEAD / `mvnw.cmd -B verify -Daudit.testcontainers=true` → 93 tests 0F 0E 7S；`Start-R4Preview.ps1 -Reuse` 8096 健康（JAR `D88F3BB6…062D`，库 `audit_r4_preview`，V34）；浏览器重跑 4 组（案件 R4-04-05、合同 R4-03-05、安全矩阵 R4-02-02、18 页溢出 R4-06-02）全部通过；API 10 端点与只读 EXPLAIN 快照落盘 / 证据 `reports/tech-upgrade/S00/20261217-053500/` / 失败：无；未复测 7 组历史浏览器与 7 项开关跳过按未验保留 / 下一步：S01-A0。
