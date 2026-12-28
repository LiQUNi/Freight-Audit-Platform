# V3-06-D 最终报告（06-09 最终复核与交付）

- 授权：用户 2026-12-27 原文“完整授权06阶段，完整完成06所有后才能停止”；V3-06 A→B→C→D 顺序实施，含门禁后本地提交；不含 push/merge/tag/release/部署用户 8086/8087 实例/真实外发/付费模型调用/真实退款。
- 分支 `v3/microservices`；base `8058e97`；最终源码实现提交：A `1ca523e`、B `e302986`、C `2606c28`；C 文档提交 `404d26a`（D 文档提交见 `git log`，本文件不记录自身提交 SHA）。
- 批次：V3-06-D（06-09），状态 PASSED；阶段 V3-06 全部批次 A/B/C/D 完成。
- 工作卡：[V3-06-D-work-card.md](V3-06-D-work-card.md)；D 证据目录：`reports/v3-microservices/V3-06/D/20261228T100408Z/`。
- 未执行：push/merge/tag/release、部署用户 8086/8087 实例、真实外发、付费模型调用、真实退款；未改 V1～V51 历史迁移与冻结阈值。

## 1. 必选验收复核（06-01～06-09）

| ID | 结论 | 证据与复核要点 |
|---|---|---|
| V3-06-01 | PASS | A `version-lock.json`（Java 21.0.11、Maven Wrapper 3.9.16、Node v24.21.0、Compose v5.5.1、迁移/契约/JAR/源码树）；A `verify.exit=0` 321 测试；C 最终源码 `verify.exit=0` 323 测试 0F/0E/8S（host 206、document 33、identity 14、audit 39、dispute 25、gateway 6）；C `version-lock.json`（head `2606c28`、755 文件、源码树 `2d4dda69…`）。未把旧报告当当前构建，跳过项 8 个均为 legacy-host 既有外部依赖类。 |
| V3-06-02 | PASS | A `synthetic-verify.json`（固定 seed 20261227、5 文件可复现）；`compose-verify.json` 9/9（migrator 退出 0、runtime 账号最小权限、跨库 CONNECT 被拒、仅网关 18099、模型 key 空）；`idea-verify.json` 6/6；`ocr-assets.log`（tessdata 摘要与 `config/ocr-lock.json` 一致）。 |
| V3-06-03 | PASS | A `browser/evidence.json` ok=true 11/11，真实 Chromium 普通账号 6 角色/双企业；两业务路径（新关系+LEGACY）、合同全链、案件到账/冲正/结案、多租户与原件保护、只读角色、1366/390 截图 13 张、横向溢出 0、页面错误 0。 |
| V3-06-04 | PASS | B `04/summary.json` 13/13：V3-00 冻结源副本恢复、五库 fresh 迁移、41 对表行数、967 事件、identity 行哈希、原件 SHA、金额、跨域引用、撤权单写拒绝、备份恢复、回退只读、重切无重复。 |
| V3-06-05 | PASS | B `05/summary.json` 14/14：四域停机/恢复、撤权/角色、模型关闭 503、分块 kill+PG 重启+resume 无重复、发布前取消旧结果可见且无半批、并发到账/超额/告警/冲正/结案、Redis fail-closed、Rabbit 确认后崩溃与未 ACK 重投递幂等。 |
| V3-06-06 | PASS | C `monolith/summary.json` 与 `four/summary.json` 均 `allPassed=true`；W1 p50 49.50/62.18ms、p95 3261.67/3248.92ms、recalc 4293.82/4288.87ms、吞吐 16.72/16.62、错误 0、取消 300/300；W2 fixed execute p50 1052.66/661ms、e2e p95 4016.26/2707ms、吞吐 0.3204/0.41355、90 唯一、72576.00；1/2/4 扩容两拓扑正确性全过且如实报告非线性；100k 每拓扑 3/3 COMPLETED、100000 行/唯一、6,048,000.00；W3 `rules.json` 100k 161175 rows/s≥90000、金额不变量错误 0；四服务隔离四场景全过。 |
| V3-06-07 | PASS | B `07/summary.json` 10/10：告警 OPEN→ACK→RESOLVED 与追踪、CSRF/角色/撤权、原件下载保护、任务→outbox→audit inbox、日志/指标/消息无密钥原文 PII（22 日志 30741 字节、prometheus 681 行扫描）。 |
| V3-06-08 | PASS | B `08/summary.json` 11/11：N/N 与四域 N-1 互换、宿主本地回退、远程无宿主双写、跨库 CONNECT 0、旧调度/seed 旁路关闭、26 过渡适配器登记、篡改/0.9 信封拒绝。 |
| V3-06-09 | PASS | 本报告、D 证据摘要/哈希/秘密扫描/许可/提交清单、交付手册演示说明、事实简历、已知限制与 [V3-06 交接](../handoff/V3-06.md)、台账 §13 齐全；未授权动作未执行。 |

### 1.1 最终源码与历史证据影响评估

- 最终业务源码树 = C 实现提交 `2606c28`（D 仅改 `docs/v3/**`）；C 最终源码完整离线回归 323 测试 0F/0E/8S、exit=0，`verify.log` 与 `version-lock.json` 归档 C 证据目录。
- B 批 04/05/07/08 证据生成于 `e302986`；此后 C 批改动仅限：`V3Harness.psm1` Postgres `--shm-size=1g` 与 audit JDBC URL 参数、audit-service multipart 限额/JDBC URL/新增 `V5__audit_performance_indexes.sql`（纯增量索引）、宿主 `audit.remote.timeout-ms` 可配置且默认 120000ms 不变、性能脚本。上述改动不改变业务状态机/金额/权限/契约语义；V5 为增量索引，audit fresh 迁移在 C 四服务栈实际验证为 `1,2,3,4,5`；B 断言影响评估为无行为变化，未重跑 B 脚本，历史证据保留原样并在交接中注明。
- C 单体拓扑证据生成于 audit 专属修复（multipart/JDBC/索引）之前；单体路径不加载 audit-service 或 audit 迁移，host 改动仅新增默认 120000ms 的可配置超时（行为等价），故单体证据仍对应当前单体行为；四服务证据全部在最终 audit-service 上重跑。

## 2. 证据摘要、哈希、秘密与许可

`reports/v3-microservices/V3-06/D/20261228T100408Z/evidence-summary.json` 记录 35 个关键证据文件字节数与 SHA256（节选）：

| 证据 | 字节 | SHA256 前 12 位 |
|---|---|---|
| A `verify.log` | 779524 | `fade30517fc8` |
| A `browser/evidence.json` | 2959 | `176e915e10f1` |
| A `compose-verify.json` | 6413 | `5ebaefc3ee8e` |
| A `idea-verify.json` | 3641 | `8a2bcb13dca1` |
| B `04/summary.json` | 19015 | `eba2c7b02c49` |
| B `05/summary.json` | 2821 | `cd9ce68a8a93` |
| B `07/summary.json` | 2249 | `cd81a2b1a53a` |
| B `08/summary.json` | 3506 | `4994745237d7` |
| C `monolith/summary.json` | 10237 | `2d4e026d2229` |
| C `four/summary.json` | 16547 | `a7cee8b4209f` |
| C `monolith/large-result.json` | 1812 | `b5d6a0f94a9b` |
| C `four/large-result.json` | 1816 | `ec8abc01c561` |
| C `rules.json` | 650 | `c0ee99f04e0c` |
| C `verify.log` | 808618 | `d9474c3d5afa` |
| C `version-lock.json` | 14934 | `d6717370446e` |

- 秘密/PII 扫描（`secret-scan.json`）：扫描 `docs/v3` 下 V3-06 报告/工作卡/README/交接共 14 个 Markdown，匹配 OpenAI key、私钥块、密码赋值、邮箱、手机号 5 类模式，命中 0，`result=CLEAN`。
- 来源与许可（`license-check.json`）：`git diff 8058e97..HEAD -- '**/pom.xml'` 为空，V3-06 未新增第三方依赖；第三方资产仅 OCR tessdata（`tesseract-ocr/tessdata_fast`，Apache-2.0，`config/ocr-lock.json` 摘要 `04c3dc0e…` 锁定，由 `Prepare-V3OcrAssets.ps1` 下载校验）、Playwright Chromium（仅演示，位于 ignored `work/browser`）、官方 PostgreSQL/RabbitMQ/Redis 镜像；仓库未提交真实业务数据/文档/凭据，合成数据固定 seed 20261227。
- 提交清单（`commits.txt`）：A `1ca523e`/`607c9a2`、B `e302986`/`79612bd`、C `2606c28`/`404d26a`；逐文件 stage，`git diff --cached --check` 通过；未 push/merge/tag/release。

## 3. 事实简历与架构取舍

### 3.1 现状事实

- 拓扑：过渡单体 `legacy-host`（保留旧读/回退路径）+ 四业务服务 `identity`、`document`、`audit`、`dispute` + `gateway`；每个服务独立库/独立 Flyway 历史/独立 runtime 账号与 FORCE RLS；跨库 CONNECT 已撤销；平台旧表与过渡适配器 26 个登记，宿主旧表写权限演练中撤销但生产退役未做。
- 业务覆盖：新关系路径与 LEGACY 路径、合同草稿/附件/映射/发布、关系复算与差额建案、案件送审/批准/登记/承运商决定/到账/冲正/重开/结案、迁移/回退、故障矩阵、可观测告警、N-1 兼容均有真实进程或真实浏览器证据；模型保持关闭（无密钥，超时用本地 loopback 桩）。
- 测试：最终源码完整离线回归 323 测试 0 失败 0 错误 8 跳过（跳过均为 legacy-host 既有外部依赖类）；C 性能证据两拓扑 `allPassed=true`，W3 100k 161175 rows/s 且金额不变量 0 错误。
- 架构收益（实测）：四服务把 audit 执行与 Web/宿主隔离，W2 fixed execute p50 661ms 优于单体 1052.66ms、e2e p95 2707ms 优于 4016.26ms；W2 扩容四服务吞吐 1.10～1.30run/s 高于单体 0.63～0.93run/s 且曲线更平滑；文档解析故障（OCR 忙/模型挂起/worker 退出）下普通业务读与结算均保持可用；W1 两拓扑吞吐接近（16.62 vs 16.72）。
- 架构成本与代价：多 4 个 JVM/库/迁移历史与连接池，资源峰值 audit 1349MB、总内存更高；audit 独立 V2 合并模式曾遗漏宿主性能索引，导致四服务 100k 复算退化为 29min/轮，补齐 V5 后恢复 2.5～3.3min/轮；四服务 100k 导入确认仍约 24 分钟；100k 同步提交超过网关 15s 响应超时需走宿主直连或容量决策；1/2/4 执行进程未线性扩展；单库/单 broker 不具备 HA/生产容量承诺。

### 3.2 关键取舍

- 保留过渡单体与旧回退路径，不借 V3-06 做全站重写/框架升级/新中间件；C 批修复均按“失败断言→调用链→最小范围→补测”执行，未改业务语义与冻结阈值。
- 性能对照在独立全新栈运行，避免历史 `audit_run`/锁表累积污染结果；W1/W2/100k 分开栈，固定预算与扩容分开报告；未达线性处如实记录。

## 4. 可复现演示脚本说明

完整命令与前置见 [交付手册](../delivery/README.md) §3～§10；五类交付材料对应关系：

1. **正常演示**：`scripts/v3/e2e-delivery.mjs`（真实 Chromium、6 普通账号、双企业、合同→附件 OCR→关系导入/复算→案件→到账/冲正/结案→LEGACY 路径→响应式）；证据 A `browser/evidence.json` 11/11。
2. **故障恢复演示**：`scripts/v3/migration-recovery-demo.ps1`（V3-00 冻结源副本→四库迁移→对账→备份恢复→回退→重切，B 04 13/13）与 `scripts/v3/Fault-Matrix.ps1`（四域停机、撤权、模型关闭、分块 kill+PG 重启+resume、Rabbit 两个确认/ACK 窗口，B 05 14/14）。
3. **金融并发与权限反证**：`Fault-Matrix.ps1` 中并发到账半额 `400,200` 净到账=claim、超额 0.01 拒绝、提前结案告警、冲正重复 409/结案重开、发布前取消旧结果可见且无半批；`Observability-Check.ps1` 验证 CSRF/角色/撤权/原件下载保护/告警确认恢复/无密钥原文 PII（B 07 10/10）；`Compat-Check.ps1` 验证 N-1 契约、无宿主双写、跨库 CONNECT 0、旧调度关闭（B 08 11/11）。
4. **性能资源报告**：`scripts/v3/Performance-Check.ps1 -Topology monolith|four -Stamp <stamp>`、`scripts/v3/bench-v3.mjs`、`legacy-host` `BenchmarkTest -Daudit.performance=true`；结果与瓶颈见 [V3-06-C 报告](V3-06-C-report.md)。
5. **合成数据准备（无需真实密钥）**：`New-V3Env.ps1` 生成 ignored 随机凭据；`node scripts/v3/generate-synthetic.mjs --out work/v3/synthetic` 固定 seed 生成 CSV/XLSX/旧数据集；`Prepare-V3OcrAssets.ps1` 按锁定摘要下载 OCR 语言资产；模型 key 为空，无付费调用/外发。

## 5. 已知限制与未验项

- **B 证据源码差异**：B 04/05/07/08 生成于 `e302986`，C 后续改动为性能配置与 V5 增量索引，未重跑 B 脚本；影响评估见 §1.1，历史证据保留原样。
- **C 单体证据时点**：生成于 audit 专属修复之前；单体不加载 audit-service/audit 迁移，host 超时默认值不变，行为等价。
- **100k 四服务导入确认耗时约 24 分钟**（源事实守卫逐行资源推导与锁表写入）；不属冻结阈值，作为剩余容量瓶颈记录，未通过关闭守卫规避。
- **网关响应超时 15s**：100k 同步导入/提交走宿主直连；生产是否异步化/调超时需单独容量决策，未改默认配置。
- **扩容非线性**：1/2/4 执行进程未线性扩展，4 档单体吞吐下降、四服务饱和；单 broker/单 DB 不宣称 HA 或生产容量。
- **IDEA GUI**：仅完成 `.run` XML 解析+同参数 JVM 启动+健康检查（6/6），未做图形界面按钮点击。
- **模型**：全程关闭/本地挂起桩，不宣称模型准确率、真实成本或 LIVE 外发效果。
- **业务边界**：未接真实承运商，不宣称真实送达/追回；未做生产停写切换、宿主旧表/旧本地写路径退役；`source_unresolved` 等 FIN 产品语义仍 OPEN（见 V3-05 交接）。
- **Compose**：隔离演练编排未设 CPU/内存限额，性能资源口径以 C 报告为准。

## 6. 停点与交接

- 到达授权终点：V3-06 全部批次完成，停止，不自动推进后续生产化/上线动作。
- 下一阶段任何动作（生产切换/退役旧路径/HA/网关超时或异步化/真实承运商/模型 LIVE）均需用户单独授权与决策。
- 交接见 [docs/v3/handoff/V3-06.md](../handoff/V3-06.md)。
