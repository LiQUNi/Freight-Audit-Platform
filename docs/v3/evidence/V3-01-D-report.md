# V3-01-D 报告：完整回归、浏览器、边界与证据

执行：2026-12-26。base `e2fd3830`（`main`）。证据根：`reports/v3-microservices/V3-01/D/20261226T074252Z/`（忽略区）。本批无迁移、无部署用户实例、无真实外发、无付费模型调用。

## 1. 环境与归属

| 项 | 值/证据 |
|---|---|
| 应用 | `127.0.0.1:8096`，`-Xmx2g`，脱离启动的 java 进程（pid 5408），`/health` = healthy、`model_available=false`、`database=up` |
| DB 容器 | 本批新建 `audit-r4-preview-pg`（label `audit.scope=r4-isolated`，`127.0.0.1:55441`，新卷 `6fb217a6…9f48`，创建 `2026-12-26T07:59:19Z`） |
| 库/角色 | `audit_r4_preview`；runtime `audit_r4_preview_runtime`（非 super/非 bypassrls/非表 owner） |
| 历史资源 | 历史同名容器仅改名为 `audit-r4-preview-pg-s04`、未启动未写入；结束后已还原；V3-00 容器 `audit-v3-00-preview-pg` 未触碰 |
| 还原 | 应用已停；本批容器已停并改名 `audit-v3-01-preview-pg`（保留证据，不删除）；无运行中容器；Docker 转发进程已停 |
| 模型 | 关闭（`audit.model-key` 为空、配额 local）；Ollama 可用仅作离线解析、不产生费用 |

## 2. 完整离线回归（V3-01-08）

命令：`clean verify -Daudit.testcontainers=true`（Testcontainers 真实 PG/Rabbit；经本批 TCP→npipe 转发）。日志 `test-results/verify.log`。

| 指标 | 值 |
|---|---|
| 结果 | **BUILD SUCCESS**，13:06 min |
| 测试 | **167**，Failures 0，Errors 0，Skipped **8** |
| 对照 V3-00 | 162 → 167（新增 `BoundaryPortsTest` 3、`ContractSamplesTest` 1、`DocumentTaskTest` 1） |
| skip 明细 | `ApplicationFlowTest`(1)、`BenchmarkTest`(1)、`HoldoutDocumentEvalTest`(1)、`ReconciliationRunTest`(1)、`LiveDocumentFlowTest`(1)、`LiveHoldoutTest`(1)、`LiveModelTest`(1)、`MixedPersistencePerformanceTest`(1)；均为既有模型/基准/特性开关跳过，未新增跳过 |
| 租户/事务 | `TenantDatabaseTest` 2/2、`SecurityBoundaryTest` 2/2、`ReconciliationOwnershipTest` 20/20、`DocumentTaskTest` 6/6（含交接失败、跨租户证据、撤权） |
| 被测源树 | `tested-source-sha256.txt`：18 个源码文件，`tree_sha256=26cf591f…869`；`diff-sha256.txt`：`ac2cab14…e906` |
| 产物 | `target/java-freight-audit-1.0.0.jar`，`sha256=15736a58…6861b`，175,116,089 B |

## 3. 普通账号浏览器（12 组）

`run-browser-suites.ps1 -Evidence <本批>`；`AUDIT_TASK=R4-04-01`；每套件独立账号、真实登录、真实 DB。

| 套件 | 结果 |
|---|---|
| relations-workflow | exit 0 |
| contract-workflow | exit 0 |
| documents-workflow | exit 0 |
| xlsx-attachment | exit 0 |
| adjustments-workflow | exit 0 |
| cases-workflow | exit 0 |
| images-workflow | exit 0 |
| statement-bill | exit 0 |
| security-matrix | exit 0 |
| page-overflow | exit 0 |
| alerts | exit 0 |
| run-recovery | exit 0 |
| 合计 | **12/12 exit 0**（`browser/suites.json`、`browser/logs/*`、`browser/run.log`） |

失败尝试如实保留：首轮因预览进程脱离后 `state.json` 的 pid 仍是已退出的旧进程，被 `r4-isolated.mjs` 隔离断言拒绝（8 套件 exit=1）；同步实际监听 pid 后重跑 12/12 通过。与业务代码无关，但未删除失败记录。

## 4. 真实 PG 租户/事务边界复核

`tenant-boundary.txt`：

| 检查 | 结果 |
|---|---|
| 表/RLS/策略 | 58 / 48 / 56，`flyway_max=49`（与 00-C 一致） |
| runtime 权限 | `rolsuper or rolbypassrls or relowner` = **f** |
| 数据存在性（owner） | `audit_run=17`、`source_document=25`、`dispute_case=1` |
| 无 space 上下文（runtime） | runs 0 |
| 其他 space（`user:b03_nobody`） | runs 0、documents 0、cases 0、carriers 0 |

即：数据真实存在，但经 runtime 角色在无/错 space 下不可见，租户隔离仍由 RLS 承担；写入失败的负例由 `TenantDatabaseTest`/`SecurityBoundaryTest` 与 B 批端口反例覆盖。

## 5. 无新增依赖/无范围外改动

- `git diff --stat` 与 `git status`：仅 6 个源码/测试文件修改、6 个新文件（boundary 10 个类 + 2 个测试），以及 V3 文档；**POM、application 配置、迁移 V1～V49、页面模板、计价/案件/核销源码零改动**。
- 端口与适配全为同进程调用，无 HTTP 客户端、无新中间件、无远程默认开启；契约文件明确远程从 02 起。

## 6. 限制与风险

- 浏览器套件覆盖现有 12 条正常流程，不等于所有异常 UI 组合；无新增页面。
- 跨服务原子性未实现（本阶段无远程），`CandidateHandoff` 的“READY 无候选”只能在本地反例中证明。
- 迁移/切换/回退只冻结方案，未演练；窗口与在线迁移仍需用户批准。
- 首轮浏览器失败说明预览进程脱离后必须同步 `state.json`；已记录操作步骤，后续阶段沿用。
