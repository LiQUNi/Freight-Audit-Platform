# V3 唯一执行台账

## 1. 授权与规划初始状态

用户当前授权：结合现有代码/文档编写根AGENTS.md、docs/v3下roadmap、各阶段intent/spec/plan及必要配套。**只改文档，不改业务代码、不启动开发。** 没有V3实施阶段、commit、push、merge、部署或收费调用授权。

规划核查base：`main` / `1167ad08fe886e4fe53e71259d826781867c08b6`，初始工作区干净。新增文件为根AGENTS.md与本包Markdown，实际清单以 `git status --short --untracked-files=all` 为准。当前未提交，无V3实现commit。不得因本台账或root规范写成而启动00。

文档包状态：**DOCS_READY**，本轮文档完整性及一致性检查通过；仅表示规划文档可审阅，不通过任何实施阶段。文档包不是V3-00工作卡。

**2026-12-26 新增授权**：用户原文“现在授权完整执行 V3-00 阶段”。据此 V3-00 进入实施，授权含 A→B→C→D 全部批次与门禁后的**本地提交**（按根 AGENTS §6），不含 push/merge/tag/部署/真实外发/收费调用。规划期“只改文档”状态被本授权取代，历史记录保留。执行 base：`493b9b64a2d107c3bf500442248d9c0daff04f55`（`main`，工作区干净）。

**2026-12-26 新增授权（V3-01）**：用户原文“现在授权完整执行 V3-01 阶段”。V3-00 已 PASSED（本地提交 `2427844`）。据此 V3-01 进入实施，授权含 A→B→C→D 全部批次与门禁后的**本地提交**，不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用。执行 base：`e2fd3830`（`main`，工作区干净）。本阶段允许在单体内新增边界端口/本地适配及对应测试，不新建 V3 服务、不迁库、不改 V1～V49 迁移。

**2026-12-26 新增授权（V3-02）**：用户原文“好的，授权执行 V3-02 阶段”。V3-01 已 PASSED（本地提交 `d86e7e57`）。据此 V3-02 进入实施，授权含 A→B→C→D 全部批次与门禁后的**本地提交**，不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用。执行 base：`9649350`（`main`，工作区干净），实施分支 `v3/microservices`。本阶段允许首次创建 `services/document-service` 实际模块、根聚合构建与 `legacy-host` 目录调整、document 本域迁移、过渡 authority 客户端与最小 facade；不创建 identity/audit/dispute 空模块，不改 V1～V49 历史迁移，不改变 AUTH/FIN 仍 OPEN 的产品语义。

**2026-12-26 新增授权（V3-03/04/05，连续三阶段）**：用户原文“现在授权完整执行 V3-03，V3-04,V3-05阶段开发，全部完成后停止”。V3-02 已 PASSED（本地提交 `abbdd50`）。据此 V3-03→V3-04→V3-05 顺序实施，每阶段含其 plan 全部批次与门禁后的**本地提交**；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。执行 base：`abbdd50`（分支 `v3/microservices`，工作区干净）。阶段顺序不可跳过：前一阶段未 PASSED 不进入下一阶段；全部三阶段完成后停止，不自动进入 V3-06。本授权允许创建 `services/identity-service`、`services/audit-service`、`services/dispute-service`、访问入口模块及其本域迁移/测试；仍不改 V1～V51 历史迁移 checksum、不改 AUTH/FIN 的产品语义（撤权即时性、重登、币种/金额政策）。

**2026-12-27 新增授权（V3-06）**：用户原文“完整授权06阶段，完整完成06所有后才能停止”。V3-05 已 PASSED（本地提交 `8058e97`）。据此 V3-06 进入实施，授权含 A→B→C→D 全部批次与门禁后的**本地提交**，不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。执行 base：`8058e97`（分支 `v3/microservices`，工作区干净）。本阶段允许新增交付脚本/Compose/IDEA 配置/文档与隔离演练所需的最小技术改动（如服务 bootstrap-only 一次性迁移模式），不改 V1～V51 历史迁移 checksum、不改产品金额/权限/状态机语义。

## 2. 阶段与固定小批次

| 阶段 | 小批次顺序 | 授权 | 实施状态 | 验收/证据/实际commit |
|---|---|---|---|---|
| V3-00 | A→B→C→D | 2026-12-26 完整阶段（含本地提交） | PASSED | A/B/C/D 见 §6；阶段交接 [V3-00](handoff/V3-00.md)；本地提交 `2427844`（SHA 由本行补录） | `24278440cb1e161ba144c096b7719f144c85698d` |
| V3-01 | A→B→C→D | 2026-12-26 完整阶段（含本地提交） | PASSED | A/B/C/D 完成；167 测试 0 失败 8 跳过、12/12 浏览器、真实 PG 边界；交接 [V3-01](handoff/V3-01.md)；本地提交 `d86e7e57` | `reports/v3-microservices/V3-01/D/20261226T074252Z/`（verify.log、browser/suites.json、tenant-boundary.txt、tested-source-sha256.txt）；`d86e7e57e2ec8ff44fb22eb772649981d37c333f` |
| V3-02 | A→B→C→D | 2026-12-26 完整阶段（含本地提交） | PASSED | A/B/C/D 完成；交接 [V3-02](handoff/V3-02.md)；本地提交 `abbdd50` | A `reports/v3-microservices/V3-02/A/20261226T090225Z/`；B `.../B/20261226T102546Z/`；C `.../C/20261226T131459Z/`；D `.../D/20261226T142653Z/` |
| V3-03 | A→B→C→D | 2026-12-26 完整阶段（含本地提交） | PASSED | 见 §10 | 完成 |
| V3-04 | A→B→C→D→E | 2026-12-26 连续授权（含本地提交） | PASSED（含未覆盖项） | A/B/C/D/E 全部执行；E 在隔离多进程环境验证默认切换、503 不变量、回退、浏览器、1/2/4 执行者与 Rabbit；全量回归 295/0F/0E/8S；本地提交 `e49ba84`；**7 项出口未覆盖，留待 V3-05/后续决策（见 §11 E 行）** | A `docs/v3/evidence/V3-04-A-{work-card,report}.md`；B 见 §11；C/D/E 见 [C](evidence/V3-04-C-report.md) / [D](evidence/V3-04-D-report.md) / [E](evidence/V3-04-E-report.md) |
| V3-05 | A→B→C→D→E | 2026-12-26 连续授权（含本地提交）；2026-12-27 追加“全部补齐” | PASSED | A 设计/盘点、B 落地 `services/dispute-service`、C 宿主默认远程组合、D 迁移/对账/单写切换、E 验收补齐：见 §12 与 [A 报告](evidence/V3-05-A-report.md)/[B 报告](evidence/V3-05-B-report.md)/[C 报告](evidence/V3-05-C-report.md)/[D 报告](evidence/V3-05-D-report.md)/[E 报告](evidence/V3-05-E-report.md)；05-01～05-10 逐条 PASS（映射见 E 报告 §4） |
| V3-06 | A→B→C→D | 2026-12-27 完整阶段（含本地提交） | PASSED | A 06-01/02/03、B 06-04/05/07/08、C 06-06、D 06-09 全部通过；最终源码 323 测试 0F/0E/8S、两拓扑性能 allPassed=true、W3 100k 161175 rows/s、隔离四场景通过；交接 [V3-06](handoff/V3-06.md)；最终报告 [V3-06-D](evidence/V3-06-D-report.md)；实现提交 A `1ca523e`、B `e302986`、C `2606c28`；文档提交 A `607c9a2`、B `79612bd`、C `404d26a`、D `288a833`；停点=授权终点，未 push/部署/外发 |
| V3-06（历史过程记录，已由上方 PASSED 行取代） | A→B→C→D | 2026-12-27 完整阶段（含本地提交） | 曾为 IN_PROGRESS | A 完成（[工作卡](evidence/V3-06-A-work-card.md)/[报告](evidence/V3-06-A-report.md)，实现提交 `1ca523e`，文档提交 `607c9a2`）；B 完成（[工作卡](evidence/V3-06-B-work-card.md)/[报告](evidence/V3-06-B-report.md)，实现提交 `e302986`）；C 进行中；见 §13 |

当前实施批次：**无（V3-00～V3-06 全部 PASSED；停点=授权终点）**。V3-06 实现提交 A `1ca523e`、B `e302986`、C `2606c28`；文档提交 A `607c9a2`、B `79612bd`、C `404d26a`、D `288a833`（SHA 由补录提交记录）。用户 2026-12-27 原文“完整授权06阶段，完整完成06所有后才能停止”；A→B→C→D 顺序实施并全部通过，阶段出口 06-01～06-09 见 [V3-06-D 最终报告](evidence/V3-06-D-report.md)，交接见 [V3-06](handoff/V3-06.md)；未 push/merge/tag/release/部署/外发/付费调用。后续（不在 V3-06 验收内，需单独授权与决策）：生产停写切换与宿主旧表/旧写路径退役、100k 导入确认与网关同步超时容量决策、HA/生产容量、IDEA GUI 点击、模型 LIVE 与真实承运商验证、`source_unresolved` 等 FIN 产品口径。

## 3. 当前决策与风险

- AUTH OPEN：首个document远程调用前需完成受信上下文与撤权协议；01-C设计、02-B落实。
- FIN OPEN：audit与剩余案件跨库前必须完成来源保护/索赔准入并发协议；01-C分析、04-B反例与决策硬门。
- 各阶段维护窗口、在途任务和新写后回退需具体方案与相应授权；默认PG原件，不强上对象存储。
- 历史同名V3与reports/v3不重用；当前reports/fixtures/work被忽略，需提供可发布合成复现与脱敏证据摘要。
- 02-C 决定：账单 CSV/XLSX 数据集解析及其 `source_document` 写入暂留宿主至 04（登记为剩余写者）；宿主只读候选投影仅由 inbox 消费者写入，内容与证据以 document 为权威。
- 02-D 决定：`tariff_rate_attachment*` 原件/行/诊断已迁 document，合同版本归属与映射快照留 audit（`tariff_version_attachment`）。同版本同内容去重收紧为全内容唯一（替代“仅完整工作簿去重”）；复核/发布门槛在请求内读一次 document 摘要（跨域读不放入业务长事务）；宿主历史附件行只读保留、切换后不新增。历史迁移 V1～V51 中 V51 与 document V4 不可逆（删列/外键），回退以新写路径加前向修复，不用旧备份覆盖新事实。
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

文档包正式交接：[规划交接](handoff/planning.md)。后续运行证据根为 `reports/v3-microservices/`，Git内小摘要为 `docs/v3/evidence/`（执行后按需创建）；V3-00～V3-02 运行证据已按批次归档。

下一动作：V3-02-A/B/C/D 全部 PASSED 并留证；按 AGENTS §6 对本阶段改动逐文件 stage（禁用 `git add .`/`-A`），核对 `git diff --cached --check/--stat` 后本地提交，不 push/部署/扩到 V3-03；下一次文档提交补录本次实现 SHA。若仅授权文档修改，保持后续批次 NOT_STARTED。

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

## 9. V3-02 实际执行记录（2026-12-26 起）

base `9649350`，分支 `v3/microservices`，阶段内未 push/部署/外发；A→D 完成后按门禁本地提交 `abbdd50`（SHA 由本次 V3-03 文档提交补录）。

| 批次 | 状态 | 工作卡/报告 | 交付 | 说明 |
|---|---|---|---|---|
| V3-02-A | PASSED | [工作卡](evidence/V3-02-A-work-card.md) / [报告](evidence/V3-02-A-report.md) | 根聚合+`legacy-host`+`services/document-service`、独立 Flyway V1、内部受理/任务/证据 API、运行账号检查 | legacy 167/0/8、document 9/0；独立启动迁移 1、owner 被拒、health UP；被测源树 269 文件 |
| V3-02-B | PASSED | [工作卡](evidence/V3-02-B-work-card.md) / [报告](evidence/V3-02-B-report.md) | 过渡 authority 端点与客户端、远程 facade、多进程领取与租约 fencing、outbox→宿主 inbox 与交接状态 | legacy 177/0/8、document 19/0，`clean verify` BUILD SUCCESS；真实两进程 6 任务两 worker 各 3/attempts=1/无多 owner；authority 宕机 503 且 0 任务；隔离容器已删除；被测源树 289 文件 `350ed564…94d3` |
| V3-02-C | PASSED | [工作卡](evidence/V3-02-C-work-card.md) / [报告](evidence/V3-02-C-report.md) | document 模型网关/脱敏、同步合同与旧账单提取、宿主远程 facade/提取代理、只读候选投影、能力标志、V3 迁移 | legacy 184/0/8、document 28/0，`clean verify` BUILD SUCCESS；两进程 + fake model（3 次，每次动作 1 次）+ 中文浏览器 7 步 PASS；投影 `CONTRACT|LEGACY|document`、提取 `VALIDATED`、outbox 已交付、document 宕机 503 且工作台 200；配额表 0 行；`document_runtime` 非特权且自有表 0；隔离容器已删除 |
| V3-02-D | PASSED | [工作卡](evidence/V3-02-D-work-card.md) / [报告](evidence/V3-02-D-report.md) | 费率附件原件/行/诊断迁 document（V4 去版本列）、audit 归属表 `tariff_version_attachment`（host V51 回填、去反向依赖）、远程 facade 与复核/发布门槛、隔离复制对账/在途收口/单写切换/新写后回退 | `clean verify` 全绿（见 `reports/v3-microservices/V3-02/D/20261226T142653Z/` 与 `work/v3-microservices/D/verify-D.log`）；复制对账行数/字节/SHA/页块序逐字相等、孤儿 0；V51 回填 1、版本列/索引删除；V4 演练旧行保留；在途 RUNNING→QUEUED→CANCELLED、outbox 0；远程上传后宿主附件/原件不增行、document+归属各 +1；三轮停机 503+恢复幂等；中文浏览器远程流程 PASS |

## 10. V3-03 实际执行记录（2026-12-26 起）

base `abbdd50`，分支 `v3/microservices`，阶段内不 push/部署/外发；A→D 完成后门禁提交。

| 批次 | 状态 | 工作卡/报告 | 交付 | 说明 |
|---|---|---|---|---|
| V3-03-A | PASSED | [工作卡](evidence/V3-03-A-work-card.md) / [报告](evidence/V3-03-A-report.md) | [ADR-002 §V3-03-A](decisions/ADR-002-identity-transition.md)、[identity-directory-and-session](contracts/identity-directory-and-session.md)、migration §6.2、宿主调用点清单 | 组件实测 Boot 4.1.3/Security 7.1.3/BCrypt 沿用；方案 A 冻结；会话/Basic/CSRF 边界、撤权顺序、6 步切换窗口与写后回退；产品语义仍 OPEN 未改；文档检查 0 问题（余 2 处历史缺口） |
| V3-03-B | PASSED | [工作卡](evidence/V3-03-B-work-card.md) / [报告](evidence/V3-03-B-report.md) | `services/identity-service`（独立 V1、24 动作 verify、authenticate/resolve、目录 API、幂等、运行账号检查、14 测试） | `clean verify` BUILD SUCCESS（14/0/0）；隔离复制 5 表行数/摘要 0 差异、BCrypt 原串可校验、邀请分组与孤儿 0、epoch 水位延续；隔离容器 health UP、owner 被拒；证据 `reports/v3-microservices/V3-03/B/20261226T152447Z/`；未提交 |
| V3-03-C | PASSED | [工作卡](evidence/V3-03-C-work-card.md) / [报告](evidence/V3-03-C-report.md) | 宿主身份端口 `IdentityDirectory`/`HttpIdentityDirectory`、`IdentityContext`（连接期不再查身份表）、登录与每请求重验委托 identity、目录写改 identity API、`IdentityAuthority` 转发、新建 `services/gateway`（前缀路由/超时/502-504/健康分区/跳转改写） | `clean verify` BUILD SUCCESS（244 方法、0 失败、0 错误、8 跳过；legacy-host 192、document 33、identity 14、gateway 5），证据 `reports/v3-microservices/V3-03/C/20261226T185121Z/verify.log`；多进程权限矩阵 14 项（移除/降级/停用→403、重登→200、identity 停机业务与登录→503 且 gateway→200、恢复→200、Basic→200）与普通多角色浏览器 9 项全过，证据 `reports/v3-microservices/V3-03/C/20261226T183331Z/`；验收中修复企业页表单 CSRF（multipart→urlencoded+头）与 gateway `Location` 入口改写（见报告 §5.3）；未提交 |
| V3-03-D | PASSED | [工作卡](evidence/V3-03-D-work-card.md) / [报告](evidence/V3-03-D-report.md) | 停宿主 seed（删除 `seedUsers` 与 `ADMIN/REVIEWER/VIEWER_PASSWORD`）、回收运行账号 8 个身份函数 EXECUTE、`/internal/identity/verify` 保留为透明代理并写明退役条件（ADR-002 §V3-03-D）、回退演练（identity→宿主反向复制 + 上一版本 `abbdd50` 认证切换后账号） | `clean verify` BUILD SUCCESS（244 方法、0 失败、0 错误、8 跳过），证据 `reports/v3-microservices/V3-03/D/20261226T203800Z/verify.log`；多进程矩阵 19 项含“身份函数泄漏=0、宿主 seed 行=0、`audit_login` permission denied”与浏览器 9 项，证据 `reports/v3-microservices/V3-03/D/20261226T190151Z/`；回退演练五表行数/摘要一致、切换后账号可登录、被移除成员空间 0；交接 [V3-03](handoff/V3-03.md)；未推送 |

## 11. V3-04 实际执行记录（2026-12-26 起）

base `1b9d597`，分支 `v3/microservices`，阶段内不 push/部署/外发。

| 批次 | 状态 | 工作卡/报告 | 交付 | 说明 |
|---|---|---|---|---|
| V3-04-A | PASSED | [工作卡](evidence/V3-04-A-work-card.md) / [报告](evidence/V3-04-A-report.md) | audit 域依赖/迁移清单、缺口 G1～G8、04-B 反例矩阵 | 只读盘点：8 个入口族约 6 000 行 Java、28 张业务表、25 个函数、V35 守卫 11 张源表；新登记 audit→dispute 四处反向读；未运行服务/DB，不产生运行证据 |
| V3-04-B | PASSED | [工作卡](evidence/V3-04-B-work-card.md) / [报告](evidence/V3-04-B-report.md) | `services/audit-service`（独立 V1、guard 协议 6 个内部接口、签名信封、RLS/运行账号检查、18 测试）、ADR-003 §V3-04-B 冻结、claim-admission 状态更新 | `mvn -B -pl services/audit-service test` 18/18（4 schema + 14 claim：6 并发争同一义务、变更与准入 10 轮竞争、过期/旧令牌/跨租户）；双进程脚本 17/17 步（`reports/v3-microservices/V3-04/B/20261226T202005Z/`）；全量 `clean verify` BUILD SUCCESS 262（192/33/14/18/5，0F/0E/8S），同目录 `verify.log`；本地提交 `471d181`（28 文件 +1775/−3），未 push |
| V3-04-C | PASSED | [工作卡](evidence/V3-04-C-work-card.md) / [报告](evidence/V3-04-C-report.md) | C1：audit 独立 V2 模式（G1/G2/G4/G5/G6 + V35 守卫整组）；C2：宿主远程 facade；C3：document 事件幂等消费/候选投影/失效不转发；C4：隔离复制与对账（15 表行数/金额/摘要一致）；C5：队列/工作台/详情页组合 | 全量 `clean verify` 274（host 195/跳过 8、document 33、identity 14、audit 27、gateway 5），失败 0；tree `e94ec4c0…`；证据 `reports/v3-microservices/V3-04/C/20261227T034022Z/` 与 `…/C4/20261227T045104Z/`；C4 单写默认切换与浏览器验证由 E 补足（E 报告第 2 节） |
| V3-04-D | PASSED | [D 报告](evidence/V3-04-D-report.md) | audit 迁入 run/引擎/调度/outbox/恢复/关系确认/账单确认（V4 = 宿主 V38～V48），宿主 15 个远程入口；D2 发布前重复计价拒绝、D4 目标修订完整性；schema 对齐补 `tracking_normalized`/`initiated_by` | 全量 `clean verify` 287 测试、失败 0、跳过 8（host 201、document 33、identity 14、audit 34、gateway 5），tree `3614e62e…`；证据 `reports/v3-microservices/V3-04/D/20261227T051754Z/`；Rabbit 多执行者、远程账单端到端、默认切换与浏览器验证由 E 补足（E 报告第 2、3 节） |
| V3-04-E | PASSED | [E 报告](evidence/V3-04-E-report.md) | 默认远程多进程链路、停 audit 503 且宿主零写、回退（`audit.remote.enabled=false`）旧读 200 与无双写、普通账号浏览器八步、1/2/4 执行者 × 3 轮、Rabbit 2 执行者；修复 6 个实现缺口（合同草稿序列化、multipart 头、网关 multipart 解析、合同查询投影、`@EnableScheduling`、账单确认 `created_by`） | 隔离容器 55448/56799（标签 `audit.scope=r4-isolated`，结束即删）；`matrix.json` 全通过（1 执行者 0.44～0.83 票/s、2 执行者 0.78～0.85、4 执行者 1.06～1.20；连接 9/17/33；409 与顺序重试如实记录）；全量 `clean verify` **BUILD SUCCESS 295/0F/0E/8S**（host 203、document 33、identity 14、audit 39、gateway 6）；证据 `reports/v3-microservices/V3-04/E/20261227T101703Z/`；本地提交 `e49ba84`（115 文件，+12374/−82，暂存树 `6348e05f…`）。**未覆盖（留待 V3-05/后续决策，不按已完成计）**：①取消与发布竞争用例；②旧 `fencing_token` 旧执行者提交被拒用例；③运行中撤权用例；④真实 PG+MQ 多 JVM 取消/重投/版本错与 S02 故障矩阵复跑；⑤隔离数据全迁（含合同/账单原件等）；⑥「关闭原计算者与扫描」到停用级（现仅配置级，旧本地路径保留可回退）；⑦固定总资源对照。明细见 [E 报告](evidence/V3-04-E-report.md) §7.1 |

## 12. V3-05 实际执行记录（2026-12-27 起）

base `85be2a6`（分支 `v3/microservices`），阶段内不 push/部署/外发。

| 批次 | 状态 | 工作卡/报告 | 交付 | 说明 |
|---|---|---|---|---|
| V3-05-A | PASSED（纯文档） | [工作卡](evidence/V3-05-A-work-card.md) / [报告](evidence/V3-05-A-report.md) | 旧资金域盘点（2 条写路径、7 处读、3 控制器、1 页面区块、9 测试类）、7 表/1 视图/函数/触发器/RLS/授权清单、状态机与角色/禁止自审冻结、金额与幂等语义、历史映射与源证据快照、双向对账断言（行数/金额/主键/摘要/业务守恒/反向/跨域）、14 项保守处理清单、05-01/03/07 设计出口 | 只读源码与 V1～V51 迁移，未启动服务/DB、未导出真实数据、未建模块；无代码/迁移/配置改动；ADR-003 与 claim-admission 仅补充实现事实澄清，FIN 产品语义仍 OPEN |
| V3-05-B | PASSED（实现） | [工作卡](evidence/V3-05-B-work-card.md) / [报告](evidence/V3-05-B-report.md) | 新模块 `services/dispute-service`：独立 Flyway V1～V3（9 表 + `recovery_balance` 视图 + FORCE RLS + 资金事实不可改写）、签名信封/identity 复核、audit 快照与 FIN 准入客户端、关系案件全状态机、LEGACY 建案/函数件/登记、兼容核销、`claim_binding` + `binding_work` 重试；audit 新增 3 个只读端点；identity 新增 10 个动作并更新契约 | `mvn -B -pl services/dispute-service test` 18/18（schema 6、workflow 6、legacy/recovery 3、binding 3，真实 PG + 真实信封，stub 只替代 identity/audit 契约）；回归 identity 14/14、audit 39/39；宿主未切换（C 批）、迁移对账/单写切换（D 批）；容器 `postgres:16-alpine` 经 relay 2375 |
| V3-05-C | PASSED（实现） | [工作卡](evidence/V3-05-C-work-card.md) / [报告](evidence/V3-05-C-report.md) | 宿主默认走 dispute：`disputeremote` 客户端/回复映射、`DisputeRemote` 组合、`Case/Recovery/DisputeService` 远程分支、`AuditApplicationService.detail/download/caseRedirect`、`QueueComposer`、`WorkspaceRepository`；dispute 新增 by-shipment/prior/run-summary 与 drafted；开关默认 true 但需 URL+共享密钥 | 隔离多进程：普通账号建企业、合同发布、关系 2 票复算 COMPLETED、关系案件 CLOSED（claim 9.12 remaining 0）、LEGACY 登记+核销到账（14.5/14.5）、宿主 dispute 表 0 行、停机 503 且零回退写入、重启恢复 200；真实 Chromium 验证 `/cases` 2 行、详情含已结案与金额；宿主定向 41/41；`ReconciliationRabbitHttpTest` 在 D 批 `clean verify` 中复跑通过 |
| V3-05-D | PASSED（含未覆盖项） | [工作卡](evidence/V3-05-D-work-card.md) / [报告](evidence/V3-05-D-report.md) | 迁移脚本 `migrate.sql`（`postgres_fdw` 同实例跨库 `insert…select`，`origin='MIGRATED'`、LEGACY `requested_*` 物化、历史差额 `source_unresolved=true`）与 `reconcile.sql`（15 项相对差额 + 映射行数），宿主写权限撤销、默认远程重启 | 隔离多进程：服务生成历史 LEGACY 案件（requested=14.5 全额到账）→ 回填宿主旧表 → 清空 dispute → 迁移；对账 15 项全 0、映射 1=1；二次执行幂等；`v5c_runtime` 直写 `permission denied`；迁移后详情/核销一致（14.5/14.5、remaining 0）；切换后新案件只落 dispute、宿主旧表行数不变；关系型差额/分配行级证据由 V3-05-E 补足 |
| V3-05-E | PASSED（验收补齐） | [报告](evidence/V3-05-E-report.md) | 最小修复：冲正不存在流水由 500 改 404（`RecoveryRepository`、`CaseRepository`）；测试基座改读出站信封头并支持来源版本变体；新增 `DisputeSettlementCompetitionTest`（并发到账/冲正至多一次/结案守恒/结案后冲正重开+审计/回执幂等）与 `DisputeAdmissionCompetitionTest`（跨 run 占用/过期许可零写入/乱序重复请求收敛） | dispute 25/25；隔离 E 批：多进程并发到账 `400,200` 净到账 10.00、关系差额/分配迁移 0 差、回款后回退核销 200 不含迁移案件且详情 404 宿主零写入、恢复远程流水无重复、0.9 信封 400、三运行账号 `f/f/f/f` 且宿主→dispute INSERT=f、文档停机案件与核销仍 200；真实 Chromium：3 行「共 3 件」、`status=CLOSED` 筛选 1 行、详情金额区、CASHIER 回款导入 UI + 模板 200、`/history` 函件列、运单页状态区 |

## 13. V3-06 实际执行记录（2026-12-27 起）

base `8058e97`（分支 `v3/microservices`），阶段内不 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。

| 批次 | 状态 | 工作卡/报告 | 交付 | 说明 |
|---|---|---|---|---|
| V3-06-A | PASSED（06-01/02/03） | [工作卡](evidence/V3-06-A-work-card.md) / [报告](evidence/V3-06-A-report.md) | `Dockerfile.v3`（OCR 5.5.0 + 锁定 tessdata + 每服务独立 UID）、`compose.v3.yml`、`deploy/v3/{init-db,roles}.sql`、`scripts/v3/{New-V3Env,Prepare-V3OcrAssets,Verify-V3Compose,Verify-V3Idea,Get-V3VersionLock}.ps1`、`scripts/v3/{generate-synthetic.mjs,e2e-delivery.mjs}`、`.run/V3 *.run.xml`、`docs/v3/delivery/README.md`；四域 `bootstrap-only` 一次性迁移；修复宿主远程费率附件清单 UUID 解析并补回归测试 | 实现提交 `1ca523e`（暂存树 `dd05c556…`，差异 hash `8e3276a9…`），文档提交 `607c9a2`；完整离线回归 321 测试 0 失败 0 错误 8 跳过（均 legacy-host 外部依赖类）、`verify.exit=0`；版本锁 `head=1ca523e`、源码树 `740` 文件 `5e7cc7de…`；Compose 9/9、IDEA 6/6、合成数据可复现 5/5；真实 Chromium 11/11、13 张 1366/390 截图、溢出 0、页面错误 0；证据 `reports/v3-microservices/V3-06/A/20261227T155345Z/` |
| V3-06-B | PASSED（06-04/05/07/08） | [工作卡](evidence/V3-06-B-work-card.md) / [报告](evidence/V3-06-B-report.md) | 隔离演练基座 `scripts/v3/{V3Harness.psm1,Sql.java}` 与 `migration-recovery-demo.ps1`（06-04）、`Fault-Matrix.ps1`（06-05）、`Observability-Check.ps1`（06-07）、`Compat-Check.ps1`（06-08）；最小修复：远程 dispute 拒绝触发 durable 告警（`CaseApplicationService`）、告警恢复允许组织 `MANAGER`（`Alerts`）并补 2 个回归测试 | 实现提交 `e302986`（9 文件，逐文件 stage、`--check` 通过）；完整离线回归 323 测试 0 失败 0 错误 8 跳过、`verify.exit=0`；版本锁 `head=e302986`、749 文件 `f2139c82…`；06-04 13/13（源副本恢复、41 对表、历史 967 事件、原件 SHA、金额、单写拒绝、备份恢复、回退只读、重切无重复）；06-05 14/14（四域停机、撤权、模型关闭 503、分块 kill+PG 重启+resume、最终发布前取消旧结果可见且无半批、并发到账/超额/告警/冲正/结案、Redis fail-closed、Rabbit 确认后崩溃与未 ACK 重投递幂等）；06-07 10/10（告警 OPEN→ACK→RESOLVED、追踪、CSRF/角色/撤权、原件下载保护、文档任务→outbox→audit inbox、日志/指标/消息无密钥原文 PII）；06-08 11/11（N/N 基线、四域 N-1 互换、宿主本地回退、远程无宿主双写、跨库 CONNECT 0、旧调度/seed 旁路关闭、26 适配器登记、篡改/0.9 信封拒绝）；证据 `reports/v3-microservices/V3-06/B/20261227T184200Z/` |
| V3-06-C | PASSED（06-06） | [工作卡](evidence/V3-06-C-work-card.md) / [报告](evidence/V3-06-C-report.md) | 性能基座 `scripts/v3/{Performance-Check.ps1,bench-v3.mjs,hang-server.mjs}`；最小修复：harness Postgres `--shm-size=1g` 对齐冻结预算；audit-service multipart 20MB/52MB、JDBC `reWriteBatchedInserts=true&prepareThreshold=0`、V5 性能索引迁移（补宿主 V26/V27/V30/V32/V33）；宿主 `audit.remote.timeout-ms` 可配置（默认 120000ms 不变） | 实现提交 `2606c28`（8 文件，逐文件 stage、`--check` 通过）；完整离线回归 323 测试 0F/0E/8S（host 206、document 33、identity 14、audit 39、dispute 25、gateway 6），`verify.exit=0`；版本锁 `head=2606c28`、755 文件 `2d4dda69…`；两拓扑 `summary.json` `allPassed=true`：W1 p50 49.50/62.18ms、p95 3261.67/3248.92ms、recalc 4293.82/4288.87ms、吞吐 16.72/16.62、错误 0、取消 300/300；W2 fixed execute p50 1052.66/661ms、e2e p95 4016.26/2707ms、吞吐 0.3204/0.41355、90 唯一、72576.00；扩容 1/2/4 正确性全过且如实记录非线性（单体 0.8792/0.9257/0.63015，四服务 1.29925/1.0958/1.25205）；100k 每拓扑 3/3 COMPLETED、100000 行/唯一、6048000.00（monolith execute p50 155200ms、four 168312ms；four 导入确认约 24min 列为剩余瓶颈）；W3 100k 161175 rows/s≥90000、金额不变量错误 0；四服务隔离 normal/ocr_busy/model_timeout/worker_exit 全过（p95 102.84/84.82/82.85/70.10ms、错误 0、结算成功、OCR 忙 7×503+1×200、worker 退出 2×503、模型仅本地挂起桩）；证据 `reports/v3-microservices/V3-06/C/20261227T215220Z/`（`verify.log`、`version-lock.json`、两拓扑 JSON/快照/日志、`rules.json`/`rules.log`） |
| V3-06-D | PASSED（06-09） | [工作卡](evidence/V3-06-D-work-card.md) / [最终报告](evidence/V3-06-D-report.md) | 最终复核矩阵 06-01～06-09、D 证据摘要/哈希（35 文件 SHA256）、秘密/PII 扫描 CLEAN（11 文档 5 类模式 0 命中）、许可检查（V3-06 无 pom 变更/无新增依赖、OCR 资产 Apache-2.0 锁定、无真实数据）、演示脚本说明（正常/故障恢复/金融并发与权限反证/性能/合成数据）、事实简历与架构取舍、已知限制、交接 [V3-06](handoff/V3-06.md)、交付手册与入口更新 | D 批仅改 `docs/v3/**` 并采集证据 `reports/v3-microservices/V3-06/D/20261228T100408Z/`；最终源码=C 实现 `2606c28`（323 测试 0F/0E/8S）；B 证据 `e302986` 与 C 单体证据时点影响评估见 D 报告 §1.1；D 文档提交 `288a833`（SHA 由后续补录提交记录）；到达授权终点停止，未 push/部署/外发 |

## 14. 2026-12-28 根 README 状态同步（文档维护）

- 用户授权：“现在查看v3更新状态，之后更新好项目的readme部分”。仅文档更新，未启动实施批次；V3-00～V3-06 保持 PASSED，当前实施批次仍为无。
- 开工核对：`main` / `c8307db83a86ac7faa222441888cb35c79500620`，工作区与暂存区干净；`git diff --name-only 2606c28 HEAD` 仅列出 V3 Markdown。
- 已核对根及模块 POM、服务入口与迁移文件、Compose、网关路由、交付手册、最终报告与关键原始证据。六份原始证据 SHA256 前 12 位与最终报告一致（A 浏览器、B 04/05、C 两拓扑摘要及 verify.log）；既有日志为 BUILD SUCCESS。本次未重跑应用测试、未核查在线服务状态。三个修改文档的 117 个相对文件/目录链接检查无缺失，git diff --check 通过。
- 更新根 [README](../../README.md)：以 V3 当前拓扑、业务功能、技术选择、隔离运行、验收数字与明确未验边界为主入口，保留历史失败及旧运行入口说明。§2 旧 IN_PROGRESS 行标为历史过程记录，未变更阶段验收结论。
- 范围：仅根 README、本台账及 [V3-06 交接](handoff/V3-06.md) 的文档维护记录；不 stage/commit/push，不启动服务、不造数、不调用模型、不部署。下一动作：用户审阅 README；其余生产化事项仍需另行授权。


## 15. 2026-12-28 独立 MyBatis 迁移前置审计（文档，不是 V3 实施）

用户明确只授权源码只读检查和持久层迁移审计文档。base main `96f9e712549281a960b35e5a1d3af5ff040568db`，开工 staged/unstaged 均为空。新增 [迁移审计](../architecture/mybatis-migration/00-current-state.md) 六份文档：当前架构、923 个 SQL 调用源位置静态清单（现行服务 496、legacy 427）、事务/RLS 目标、逐批计划、回归/基准、风险；动态调用/事务实际运行仍待后续核验。只跑 git status/diff/ls-files/grep、源码读取与 Node 静态分析、文档编号和源行检查；rg 不可用、python shim 无法运行，改用 Git/Node，不影响源码只读。未运行应用测试、未启动服务、未连接 DB/Redis/Rabbit、未造数据、未改业务源码/POM/配置/迁移/脚本/测试、未 stage/commit/push/部署。V3-00～06 状态与历史证据不变。下一步等待用户授权，先确定基础设施例外、legacy 兼容范围及性能门槛，再按 M00 开始，不得越级。见 [本次交接](handoff/mybatis-migration-audit.md)。


## 16. 2026-12-29 MyBatis 七阶段文档规划（独立、未实施）

用户同意在项目 docs 下生成方案，非 P0 或后继阶段实施授权。base main `96f9e712549281a960b35e5a1d3af5ff040568db`；开工已存在上次 6 份静态审计与 V3 记录未提交，保留。新增 [P0–P6 入口](../architecture/mybatis-migration/README.md)、7×3 intent/spec/plan、29 个规划小批次、[923 J ID 归属](../architecture/mybatis-migration/06-jdbc-allocation.md)、[迁移台账](../architecture/mybatis-migration/ledger.md) 与 [交接](../architecture/mybatis-migration/handoff/planning.md)，原 M00–08 技术路线保留并补对照。所有阶段 NOT_STARTED、测试 NOT_RUN；未改业务代码/POM/配置/迁移/脚本/测试，未启动服务或数据库，未 stage/commit/push/部署；历史 V3 状态不变。下一动作等待明确 P0 授权和范围/决策/基线复核。


## 17. 2026-12-29 Docker 存储迁移后恢复核查（独立运维，阻塞）

用户授权重建本项目被误删的 Docker 容器，存储目标为 D:\appdata\Docker；不构成 MyBatis 实施或数据删除/覆盖授权。当前分支 v3/mybatis-migration，HEAD 06fc417f6a5313646efe517f80ec56673c64bb80；原有 ledger 改动及未跟踪的 MyBatis 审计交接保留。已只读检查 Compose、运行入口、现有构建产物及 Docker 目录；Docker Desktop Linux Engine named pipe 拒绝访问，未能确认容器、镜像、卷、网络或数据存续，未执行构建、启动、迁移、恢复或删除。暂停在数据保护门禁，下一步先由可访问 Docker 的终端获取只读资源清单，核对原卷及 Compose 项目后再重建。见 [恢复交接](handoff/docker-storage-recovery-20261229.md)。V3、MyBatis 阶段状态不变。


- 2026-12-29 补充：用户终端确认当前引擎容器、卷和镜像清单为空；Agent 仍无法访问 Docker named pipe。V3 Compose 静态解析 15 服务/3 卷通过；未执行重建，未宣称原数据已恢复。后续按恢复交接在有权限终端进行。


- 2026-12-29 容器重建结果：用户终端清单 15/15 服务存在，9/9 常驻 healthy，6/6 一次性初始化 Exited (0)。Agent 无 Docker API 权限，网关登录页请求 6 秒超时，未独立验证业务入口；目标 VHD 增长至 9461301248 字节。容器层重建已由用户完成，历史数据恢复与页面验证未完成；详情见恢复交接，不改变 V3/MyBatis 阶段状态。

## 18. 2026-12-30 等总资源复算对照（独立实验）

- 用户明确授权：在单体/微服务总 CPU、内存和数据库资源一致的条件下重新测试，判断简历性能指标是否成立。仅隔离构建/合成压测/证据，不授权业务优化、用户实例变更或 Git 提交。
- 批次 `PERF-EQUAL-20261230`，状态 COMPLETED（独立实验，未提交）；[工作卡与预冻结方法](evidence/PERF-EQUAL-20261230-work-card.md)、[实际报告](evidence/PERF-EQUAL-20261230-report.md)、[交接](handoff/PERF-EQUAL-20261230.md)。分支 `v3/microservices-perf-equal-20261230`，base `0f47800b6233944d40c119a921a9d7cdcfbafefb`；开工 staged/unstaged 干净。
- 历史 V3-06-06 报告的固定执行进程不等于固定应用总预算；本次补测单列，不覆盖旧样本/失败，不预先认定微服务提速。当前源码还包含 MyBatis 迁移，旧 Windows/JAR 数字不可作为本次实验对照。
- 当前离线 package 成功，跳过应用测试；现有用户 V3/监控运行中，保持不动。新资源仅 `fa-eq-20261230-*`、标签 `audit.scope=perf-equal-20261230`，源码/POM/正式配置/历史迁移不改。新脚本在 `work/v3-microservices/perf-equal-20261230/`，证据在 `reports/v3-microservices/PERF-EQUAL-20261230/`。
- 首次预检查的Hikari环境参数绑定失败（exit1）完整保留，改精确CLI属性后初始化成功；未改业务源码或实验预算。正式runner最终exit0，六fresh trial按M/F/F/M/M/F完成，每拓扑90任务、180/180正确（1200评估/1200唯一收费/72576.00）、0客户端错误/正确性失败/OOM；六轮实际硬预算相同、七关键索引每轮一致，analyze/postcheck均exit0。
- 结果：pooled客户端P95单体2820.91ms/四服务2956.47ms（四服务耗时+4.81%），三trial吞吐中位数0.46586/0.45782run/s（四服务-1.72%）；逐轮收益方向不稳定，**不支持简历继续写等资源提速或旧29.1%提升**。执行P50缩短6.53%不能替代整体指标。共享宿主/小样本/loopback独立JVM/当前MyBatis实现等限制见报告，不推导普遍架构退化。
- tested source hash `3b95b8cf6f070f26dacac519e3975b254283dc92c523e787a3867b77ec1bd84d`，源/JAR结束哈希一致；249文件SHA清单及summary/trials.csv/postcheck齐全，正式完成时刻2026-12-30 12:24:29 UTC。35个原容器ID/原运行健康状态保留，本次标签容器/卷/网络全部清理，用户卷未操作。
- 本次仅4份Markdown与忽略目录新脚本/证据；无stage/commit/push，无应用完整回归/浏览器/其他容量/故障/迁移/LIVE复跑。历史V3/MyBatis状态与失败保留，不将此子实验写作阶段重新PASSED；授权终点停止，下一动作为用户审阅报告和调整简历。

## 19. 2026-12-30 等资源性能热点优化（独立批次）

- 用户新增授权：“那你帮我分析一下微服务为什么反而变慢了，看看能不能在同等资源下优化性能”。批次 `PERF-OPT-20261230` COMPLETED_WITH_LIMITATIONS（隔离实验/实现/离线核验完成，当前在线复核不可用）；允许定位、必要最小源码/配置优化、针对性测试及隔离复测，不部署用户实例、不提交/push。见 [工作卡](evidence/PERF-OPT-20261230-work-card.md)。
- base仍为 `0f47800b6233944d40c119a921a9d7cdcfbafefb`，分支 `v3/microservices-perf-equal-20261230`；此前4份Markdown未提交改动保留，旧PERF-EQUAL证据不覆盖。
- 当前先以原JAR进行独立短诊断，采集真实请求耗时、输入清单大小及PG语句统计；状态轮询完整input_manifest和1000ms调度为候选热点，尚未据此宣称根因或提速。新资源仅 `fa-opt-20261230-*` 与标签 `audit.scope=perf-opt-20261230`，用户35个原容器及卷不动。
- 过程定位：gateway/直连host状态请求中位34.38/32.13ms，full run SQL均值2.74ms并读203116字节manifest，未作为首要修复；闭包117.56ms/锁56.12ms正确性保护不删。汇总原224.36ms为候选，第一版物化CTE应用均值806.65ms、吞吐下降，拒绝交付并保留失败；第二版保留基表billing连接、合并统计扫描。当前仅2个Mapper与1个真实PG测试改动。
- 验证：首轮41项0F/0E/1S，第二版复验10项0F/0E/1S（有重叠，不相加为51唯一项）；原capacity条件跳过。三版本同库jsonb精确等值/RUNTIME_RLS_OK；原/第二版同驱动参数化JDBC中位13.540/8.343ms，仅为局部SQL证据。
- 因未改SQL跨时段也明显波动，正式前修订为四服务自身B/O/O/B/B/O：原锁定JAR+1000ms与当前JAR+100ms，每variant3×30、相同每服务资源与总预算；未启动的M/F方案不计已执行。13:05:11 UTC起运行，样本全保留，结果未齐不写提速。原JAR逐个SHA核对，未修改默认配置/用户实例；方法和后续见 [报告](evidence/PERF-OPT-20261230-report.md) 与 [交接](handoff/PERF-OPT-20261230.md)。
- 2026-12-31接续：六轮已于2026-12-30 13:47:33 UTC后台完成；180/180正确、0客户端错误/正确性失败/OOM，42项关键索引相同。原/新pooled端到端P95 4571.279/3814.364ms（降低16.56%），三轮完成速率中位0.258915/0.296717run/s（提升14.60%），三对均同方向；执行P50增加5.04%，收益主要在等待，不宣称算法或架构拆分加速。
- 最终源定向10项9执行通过/1原capacity跳过，0F/0E；初版41项为旧候选结果，不相加或冒充最终全套。源码与旧/新JAR哈希一致，逐JAR类/依赖内容只有两Mapper变化；tested source hash `0f25bed93fb54917d670f559d45d08042f4ded2c37072e17bddcac7c9b592b10`。增加可选Compose轮询配置和复现说明，基础默认1000ms不变，假凭据静态解析检查通过。
- 六轮清理/停止快照完备，最后11原运行容器stats同ID；当前Docker named pipe不存在，未启动引擎，当前35容器健康/实时空资源清单未复核，不伪造在线通过。没有部署/更新用户实例、stage/commit/push；旧失败/历史阶段状态保留。当前结束于报告审阅与简历口径建议。

## 20. 2026-12-31 默认100ms领取间隔（独立小批次）

- 用户授权直接默认0.1秒，无需额外启用。批次 `PERF-DEFAULT-20261231` COMPLETED（源码/离线验证完成，未部署），见 [工作卡](evidence/PERF-DEFAULT-20261231-work-card.md) 与 [交接](handoff/PERF-DEFAULT-20261231.md)。分支及base HEAD同上，既有改动保留。
- audit-service/legacy-host 资源配置默认与 worker 注解后备均改100ms，保留环境和属性覆盖；可选Compose不再是启用100ms的前提。两个模块编译成功，调度测试5/5通过，0失败/错误/跳过；无完整回归、压测重跑或在线核查。
- 新默认须重建并更新实例后生效，当前用户容器未更新；显式旧1000配置仍优先。历史PERF-OPT的默认1000描述对应当时版本，180任务和16.6%/14.6%数据不覆盖、不冒充本批重测。无stage/commit/push/部署，其他V3/MyBatis状态不变。
