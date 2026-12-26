# V3 唯一执行台账

## 1. 授权与规划初始状态

用户当前授权：结合现有代码/文档编写根AGENTS.md、docs/v3下roadmap、各阶段intent/spec/plan及必要配套。**只改文档，不改业务代码、不启动开发。** 没有V3实施阶段、commit、push、merge、部署或收费调用授权。

规划核查base：`main` / `1167ad08fe886e4fe53e71259d826781867c08b6`，初始工作区干净。新增文件为根AGENTS.md与本包Markdown，实际清单以 `git status --short --untracked-files=all` 为准。当前未提交，无V3实现commit。不得因本台账或root规范写成而启动00。

文档包状态：**DOCS_READY**，本轮文档完整性及一致性检查通过；仅表示规划文档可审阅，不通过任何实施阶段。文档包不是V3-00工作卡。

**2026-12-26 新增授权**：用户原文“现在授权完整执行 V3-00 阶段”。据此 V3-00 进入实施，授权含 A→B→C→D 全部批次与门禁后的**本地提交**（按根 AGENTS §6），不含 push/merge/tag/部署/真实外发/收费调用。规划期“只改文档”状态被本授权取代，历史记录保留。执行 base：`493b9b64a2d107c3bf500442248d9c0daff04f55`（`main`，工作区干净）。

**2026-12-26 新增授权（V3-01）**：用户原文“现在授权完整执行 V3-01 阶段”。V3-00 已 PASSED（本地提交 `2427844`）。据此 V3-01 进入实施，授权含 A→B→C→D 全部批次与门禁后的**本地提交**，不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用。执行 base：`e2fd3830`（`main`，工作区干净）。本阶段允许在单体内新增边界端口/本地适配及对应测试，不新建 V3 服务、不迁库、不改 V1～V49 迁移。

## 2. 阶段与固定小批次

| 阶段 | 小批次顺序 | 授权 | 实施状态 | 验收/证据/实际commit |
|---|---|---|---|---|
| V3-00 | A→B→C→D | 2026-12-26 完整阶段（含本地提交） | PASSED | A/B/C/D 见 §6；阶段交接 [V3-00](handoff/V3-00.md)；本地提交 `2427844`（SHA 由本行补录） | `24278440cb1e161ba144c096b7719f144c85698d` |
| V3-01 | A→B→C→D | 2026-12-26 完整阶段（含本地提交） | PASSED | A/B/C/D 完成；167 测试 0 失败 8 跳过、12/12 浏览器、真实 PG 边界；交接 [V3-01](handoff/V3-01.md)；本地提交 `d86e7e57` | `reports/v3-microservices/V3-01/D/20261226T074252Z/`（verify.log、browser/suites.json、tenant-boundary.txt、tested-source-sha256.txt）；`d86e7e57e2ec8ff44fb22eb772649981d37c333f` |
| V3-02 | A→B→C→D | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |
| V3-03 | A→B→C→D | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |
| V3-04 | A→B→C→D→E | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |
| V3-05 | A→B→C→D | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |
| V3-06 | A→B→C→D | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |

当前实施批次：无（V3-01 PASSED，本地提交 `d86e7e57`；等待 V3-02 授权）。每次授权追加原文范围/来源、前置、有效阶段与允许提交范围，再按模板开工作卡。一个批次跨会话保留同ID；不得引用历史授权代替。

## 3. 当前决策与风险

- AUTH OPEN：首个document远程调用前需完成受信上下文与撤权协议；01-C设计、02-B落实。
- FIN OPEN：audit与剩余案件跨库前必须完成来源保护/索赔准入并发协议；01-C分析、04-B反例与决策硬门。
- 各阶段维护窗口、在途任务和新写后回退需具体方案与相应授权；默认PG原件，不强上对象存储。
- 历史同名V3与reports/v3不重用；当前reports/fixtures/work被忽略，需提供可发布合成复现与脱敏证据摘要。
- V2报告为历史结果，本轮未复跑；历史性能/留出失败、LIVE/GUI限制保留。

## 4. 本轮实际执行与未执行

已执行：只读Git状态/HEAD/文件清单，读取POM/迁移与关键源码、历史业务规格和V2交接；使用architecture-review方法核查业务/数据边界；编写V3文档。java-migration技能经阅读确认是JDK升级方法，本任务不升级JDK，不采用其代码修改步骤。

规划期定位：DocumentTaskWorker任务完成与候选创建同事务；SourceDocuments跨旧表字节回落；TenantTransactions事务内身份重验；CaseRepository来源JOIN/收费行锁/待调整检查/差额确认及allocationLimit。对应记录在baseline和ADR。

未执行：应用编译/测试/性能/浏览器、Docker启动、数据库读写迁移、真实模型、真实外发、Git stage/commit/push。未检查运行实例在线状态。

文档检查记录：

| 实际检查 | 命令/执行方式 | 结果 |
|---|---|---|
| 第一轮链接/断言/阶段检查 | PowerShell内存遍历AGENTS.md及docs/v3 Markdown，检查相对链接、结尾/空白、阶段三文档、spec ID唯一性/引用、小批次存在性 | exit 0；42文件、7阶段、62断言、29计划批次，issues=0 |
| 可复现规划检查 | 执行 [validation第7节](validation.md#7-文档检查) 的完整PowerShell代码块；只读本地文件/Git | exit 0；`{"files":42,"assertions":62,"batches":29,"issues":0}` |
| 范围/暂存/旧源保护 | `git status --short --untracked-files=all`、`git diff --name-only`、`git diff --cached --name-only`、`git diff --check`，及检查块内的diff --quiet | 仅42个新增Markdown；tracked/staged diff为空；check exit 0；未stage/commit |
| 人工一致性复核 | 对照源码检查文档候选事务、旧原件回落、身份事务重验、收费行锁与金额；对照AGENTS/roadmap/spec/plan/ADR复核授权与停点 | AUTH在02远程前、FIN在04跨库前；单写/新写后回退/Git及skills冲突规则一致；历史结果未改写 |

一次提取检查代码块的工具编排因字符串引用在执行前失败，未运行shell、未写文件；修正引用后的可复现检查exit 0。上述均为文档检查，不是业务验收，也没有启动任何实施批次。

## 5. 证据、提交与下一动作

文档包正式交接：[规划交接](handoff/planning.md)。后续运行证据根为 `reports/v3-microservices/`，Git内小摘要为 `docs/v3/evidence/`（执行后按需创建）；当前没有V3运行证据。

下一动作：V3-01 已 PASSED 并本地提交 `d86e7e57`；等待用户明确授权 V3-02。收到后先核查 HEAD/工作区→登记授权→建 V3-02-A 工作卡与独立分支，再创建 document 服务；不得直接迁库、复用 V3-01 授权或跳过 02-B 身份反例。若仅授权文档修改，继续保持 V3-02 及以后 NOT_STARTED。

## 6. V3-00 实际执行记录（2026-12-26 起）

| 批次 | 状态 | 工作卡/报告 | 证据根 | 说明 |
|---|---|---|---|---|
| V3-00-A | PASSED | [工作卡](evidence/V3-00-A-work-card.md) / [报告](evidence/V3-00-A-report.md) | `reports/v3-microservices/V3-00/A/20261226T055040Z/` | 只读盘点：HEAD/工作区/依赖/49 迁移/fixtures/历史证据/端口归属；旧 target JAR 非当前 HEAD 产物，登记未知项 |
| V3-00-B | PASSED | [工作卡](evidence/V3-00-B-work-card.md) / [报告](evidence/V3-00-B-report.md) | `reports/v3-microservices/V3-00/B/20261226T060154Z/` | 122 方法级映射、51 表/46 函数/40 触发器/74 FK 静态清单；精确定位文档候选事务、身份重验、案件收费锁、V35 闭包；API 兼容矩阵（动态响应待 C） |
| V3-00-C | PASSED | [工作卡](evidence/V3-00-C-work-card.md) / [报告](evidence/V3-00-C-report.md) / [profile](evidence/V3-00-performance-profile.md) | `reports/v3-microservices/V3-00/C/20261226T060401Z/` | `clean verify` exit 0（162/0F/0E/8S，JAR `17B9ADAC…2276B`）；12/12 普通账号浏览器 exit 0（含 1200 票重启恢复/续算/取消）；3 轮混合 360 样本 0 错误、1200 票 15 个完整运行、100k 规则 150 610 rows/s；fresh 库 58 表/46 函数/70 触发器/79 FK/56 策略、runtime 非 super/bypass；恢复演练 84 项 0 差异；性能 profile 已冻结并记录未达缺口（30 运行、1000 ops 等） |
| V3-00-D | PASSED | [工作卡](evidence/V3-00-D-work-card.md) / [交接](handoff/V3-00.md) | `reports/v3-microservices/V3-00/C/20261226T060401Z/db/restore/` | 恢复演练 84 项指标 0 差异（dump 12.78 MB → `audit_r4_restore`）；`artifacts.sha256`/`commands.txt`/`summary.md` 就位；环境还原（应用/容器停止、历史容器名恢复、`work/r4/preview` 复原）；待门禁后本地提交 |

环境动作：为 C 批 Testcontainers 启动了本机 Docker Desktop（Engine 29.8.2，执行中曾退出并重启）；创建本批新容器 `audit-r4-preview-pg`（label `r4-isolated`、`127.0.0.1:55441`、新卷）与库 `audit_r4_preview`，历史容器仅改名 `audit-r4-preview-pg-s04`（未启动/未写入），完成后按工作卡还原名称；未触碰 8086/8087、55435、历史 preview 卷、Redis 6379。Testcontainers 命名管道存在性检查在本机不可用，测试期用 ignored `work/v3-microservices/C/docker-relay.ps1` 的 127.0.0.1:2375 TCP→npipe 转发绕行，未改仓库脚本与用户 Docker 配置。

已知基线缺口（非本阶段引入）：`docs/v3/baseline.md`、`docs/v3/invariants.md` 各有一处相对链接指向 `../12-领域模型状态与业务不变量.md`，该历史文档已随 `docs/v2_plan/` 迁移；HEAD `493b9b6` 即存在。本阶段未改这两个规范文档，留待后续文档批次决定修正。

## 7. 后续追加记录格式

每批追加：授权、阶段/批次、base/分支、工作卡、允许文件、完成行为、未完成行为、实际命令/exit/分母/证据/hash、spec ID、ADR、tested source/产物、实际commit（无则明确）、状态、交接及下一条动作。旧记录保留历史，不将失败重写为通过。

## 8. V3-01 实际执行记录（2026-12-26 起）

base `e2fd3830`（`main`），阶段内未 push/部署/外发。阶段本地提交：`d86e7e57e2ec8ff44fb22eb772649981d37c333f`（40 文件，+1567/−80；SHA 由本 §8 之外的后续文档提交补录）。

| 批次 | 状态 | 工作卡/报告 | 交付 | 说明 |
|---|---|---|---|---|
| V3-01-A | PASSED | [工作卡](evidence/V3-01-A-work-card.md) / [报告](evidence/V3-01-A-report.md) | [data-ownership](data-ownership.md) | 静态提取 51 表/46 函数/74 FK + 00-C 58 表/70 触发器口径；58 表、1 视图、46 函数、40 触发器名、批处理元数据均有唯一 owner 与迁移阶段；混合表逐列；跨域 FK/触发器替代清单；FIN 反向依赖事实 |
| V3-01-B | PASSED | [工作卡](evidence/V3-01-B-work-card.md) / [报告](evidence/V3-01-B-report.md) | `boundary/` 5 端口 + 5 本地适配；调用方改接 | `BoundaryPortsTest` 3/3、`DocumentTaskTest` 6/6（含交接失败无候选、跨租户证据 404、撤权任务 CANCELLED）BUILD SUCCESS；未改迁移/POM/配置/计价/案件 |
| V3-01-C | PASSED | [工作卡](evidence/V3-01-C-work-card.md) / [报告](evidence/V3-01-C-report.md) | contracts 4 份 + README、ADR-002/003 补充、migration §6、architecture §5、示例校验测试 | AUTH 协议技术细节冻结（产品语义仍 OPEN）；FIN 候选协议与 04 硬门；N/N-1 与契约测试计划；分域迁移/切换/回退与构建目录；`ContractSamplesTest` 1/1 |
| V3-01-D | PASSED | [工作卡](evidence/V3-01-D-work-card.md) / [报告](evidence/V3-01-D-report.md) | 回归/浏览器/边界证据、交接 | `clean verify` BUILD SUCCESS：167 tests / 0 fail / 0 err / 8 skip（既有模型/基准/开关），13:06；12/12 浏览器 exit 0；58 表/48 RLS/56 策略、runtime 非特权、错 space 0 行；环境已还原（应用停、容器停并改名 `audit-v3-01-preview-pg`、历史名还原、无运行容器）；本地提交 `d86e7e57` |
