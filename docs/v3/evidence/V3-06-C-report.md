# V3-06-C（06-06 性能容量）执行报告

- 批次：V3-06-C；阶段 V3-06（06-01～06-09），当前授权“完整授权 06 阶段，完整完成 06 所有后才能停止”。
- 分支/基线：`v3/microservices`，base `79612bd`（B 文档提交）；未 push/merge/tag/release/部署用户 8086/8087/真实外发/付费模型/真实退款。
- 冻结口径：[V3-00 性能画像](V3-00-performance-profile.md)；[06-06 规格](../phases/V3-06-delivery/spec.md)；[验证规范](../validation.md) §3；不改阈值、不删失败轮次、不缩样本。
- 隔离环境：Docker Desktop relay `tcp://127.0.0.1:2375`，每拓扑/工作负载独立容器标签与端口；`JAVA_TOOL_OPTIONS=-Xmx2g`；Postgres 容器 `--shm-size=1g`（对齐冻结资源预算，见 §8 修复 1）。
- 证据目录：`reports/v3-microservices/V3-06/C/20261227T215220Z/`（`monolith/`、`four/`、`rules.json`、`rules.log`）。
- 工具：`scripts/v3/Performance-Check.ps1`（编排/采集/评估）、`scripts/v3/bench-v3.mjs`（Node 24 性能客户端）、`scripts/v3/hang-server.mjs`（本地 loopback 挂起桩，无外发）。

## 1. 结论

| 工作负载 | 拓扑 | 冻结阈值 | 实测 | 结论 |
|---|---|---|---|---|
| W1 在线混合（3 轮×1200 ops） | monolith | 错误 0；p50≤67ms；p95≤3494ms；recalc e2e p95≤5222ms；吞吐≥8.8ops/s；取消全 CANCELLED | 错误 0；p50 49.50ms；p95 3261.67ms；recalc p95 4293.82ms；16.72ops/s；取消 300/300 | PASS |
| W1 在线混合（3 轮×1200 ops） | four | 同上 | 错误 0；p50 62.18ms；p95 3248.92ms；recalc p95 4288.87ms；16.62ops/s；取消 300/300 | PASS |
| W2 1200 票固定（1 执行进程，3 轮×30 完整运行） | monolith | 稳态 execute p50≤1300ms；e2e p95≤5375ms（轮1≤13077ms）；吞吐≥0.20run/s；正确性/金额不变量 0 错误 | execute p50 1052.66ms；e2e p95 4016.26ms（轮1 4034.72ms）；0.3204run/s；90 完整/90 唯一；1200 行；金额 72576.00 一致 | PASS |
| W2 1200 票固定（1 执行进程，3 轮×30 完整运行） | four | 同上 | execute p50 661ms；e2e p95 2707ms（轮1 2799ms）；0.41355run/s；90 完整/90 唯一；金额 72576.00 一致 | PASS |
| W2 扩容 1/2/4 执行进程（每档 3 轮×30） | monolith / four | 仅正确性/金额不变量/0 错误（扩容档不套固定阈值） | 两拓扑 3 档均 90 完整/90 唯一、1200 行、金额 72576.00、错误 0 | PASS |
| W3 规则吞吐（100k 票） | 进程内（legacy-host `BenchmarkTest`） | 100k ≥90000 rows/s；金额不变量 0 错误 | 100k 161175 rows/s；错误 0（1k/10k 同步记录） | PASS |
| 100k 票复算（每拓扑 ≥3 次完整运行） | monolith | ≥3 次 COMPLETED；100000 行、100000 唯一收费行、金额 6,048,000.00 与 1200 票口径一致 | 3/3 COMPLETED；100000/100000；6,048,000.00；比例校验通过 | PASS |
| 100k 票复算（每拓扑 ≥3 次完整运行） | four | 同上 | 3/3 COMPLETED；100000/100000；6,048,000.00；比例校验通过 | PASS |
| 文档解析隔离（四服务） | four | 正常/OCR 忙/模型超时/worker 退出：业务读 p95 相对正常劣化≤50%、错误 0、结算成功；模型超时无付费调用；worker 退出上传 503 | 正常 p95 102.84ms；OCR 忙 84.82ms；模型超时 82.85ms；worker 退出 70.10ms；错误均 0；4 场景结算成功；模型调用仅本地挂起桩；OCR 忙上传 7×503+1×200，worker 退出上传 2×503 | PASS |

汇总：`monolith/summary.json` `allPassed=true`；`four/summary.json` `allPassed=true`；`rules.json` 100k 吞吐 161175≥90000 且不变量错误 0。

## 2. 工作负载与判定口径

- W1：8 租户 × 8 客户端 worker，固定一 worker 一租户；每轮 1200 ops 冻结 mix（relation_list 180、relation_detail 180、contract_list 120、case_list 120、alerts 60、eligible 60、recalc 140、cancel 100、contract_publish 120、case_create_submit 120），3 轮 + 16 次 warmup；nearest-rank 分位；同源冲突组用同租户同合同两 input 并发提交（409 记为业务冲突并校验另一 run 完成），独立复算/取消使用独立租户与 input；取消后等待终态 CANCELLED。
- W2：4 租户各 1 合同 + 1 个 1200 票输入；固定档 1 客户端 worker 串行 30 runs/轮×3 轮；扩容档 4 客户端 worker 固定 slot 租户，1/2/4 个额外执行进程各 3 轮×30；warmup 2 次；每 1000ms 轮询；`audit_run` 时间戳计算 submit（created-request）/queue（started-created）/execute（finished-started）/e2e（client 提交到 COMPLETED），校验每个 run 1200 条 assessment、1200 条唯一 charge_revision、expected_total=72576.00、90 个唯一 run。
- 100k：独立全新栈运行（避免 W1/W2 历史 `audit_run` 清单放大导入触发器扫描），100000 票同一合同；3 次复算；校验 100000 行/唯一收费行、expected_total=6,048,000.00 且与 1200 票期望按比例一致（72576.00×100000/1200=6,048,000.00）。
- W3：`legacy-host` `BenchmarkTest`，`-Daudit.performance=true`，1k/10k/100k 票；取 100k 中位吞吐与金额不变量错误数。
- 隔离场景：四服务栈正常为基线；OCR 忙上传 8 份 `scanned.pdf`；模型超时用本地 `hang-server.mjs` 挂起并上传 4 份 `normal.pdf`；worker 退出停 document 后上传 2 份 `normal.pdf` 期望 503；各场景并行 200 次独立读（4 worker、7 类 GET）+ 本场景案件 CASHIER 到账/REVIEWER 结案；对比业务读 p95。
- 资源/GC/DB：采样 `work/<tag>/run/*.pid` 对应进程（host/identity/gateway/额外 host 或 audit worker/document/dispute）的 RSS/峰值 RSS/CPU 秒/线程数，以及 host/audit 数据库 commits/rollbacks/连接/活跃/lockWaits/库大小、host/document/audit `jvm_gc_pause_seconds`。

## 3. W1 实测明细

### 3.1 monolith

- 命令：`pwsh -NoProfile -File scripts/v3/Performance-Check.ps1 -Topology monolith -Stamp 20261227T215220Z`
- 结果：`monolith/w1-result.json`、`monolith/summary.json` → `checks.w1`。
- 稳态（3 轮中位）：p50 49.50ms、p95 3261.67ms、p99 4285.02ms、recalc e2e p95 4293.82ms、吞吐 16.72ops/s、业务冲突 209（均 same_source_conflict，409 语义）、错误 0、取消 300/300。
- 分轮：轮1 p50 52ms / p95 3279ms / recalc p95 4316ms / 16.59ops/s / 取消 100/100；轮2 50/3267/4301/16.72/100；轮3 49/3256/4287/16.72/100。

### 3.2 four

- 命令：`pwsh -NoProfile -File scripts/v3/Performance-Check.ps1 -Topology four -Stamp 20261227T215220Z`
- 结果：`four/w1-result.json`、`four/summary.json` → `checks.w1`。
- 稳态：p50 62.18ms、p95 3248.92ms、p99 4279.40ms、recalc e2e p95 4288.87ms、吞吐 16.62ops/s、业务冲突 209、错误 0、取消 300/300。
- 分轮：轮1 p50 66ms / p95 3273ms / recalc p95 4314ms / 16.49ops/s / 取消 100/100；轮2 61/3250/4288/16.62/100；轮3 64/3248/4290/16.62/100。

## 4. W2 与扩容实测明细

### 4.1 monolith

- 固定档（1 执行进程；`monolith/w2-fixed.json`）：3 轮中位 submit p50 516ms、queue p50 1074ms、execute p50 1052.66ms、e2e p95 4016.26ms（轮1 4034.72ms）、吞吐 0.3204run/s；90/90 唯一 COMPLETED、1200 assessment/run、expected_total 72576.00、错误 0。
- 分轮 execute p50：1004 / 1167 / 939ms；e2e p95：4035 / 4102 / 3931ms；rps：0.3302 / 0.3068 / 0.3340。
- 扩容档（`monolith/w2-scale-{1,2,4}.json`）：

| 额外执行进程 | execute p50(ms) | e2e p95(ms) | 吞吐(run/s) | 正确性 |
|---|---|---|---|---|
| 1 | 1065.51 | 5163.24 | 0.8792 | 90/90 唯一、金额一致、错误 0 |
| 2 | 1140.13 | 5304.56 | 0.9257 | 同上 |
| 4 | 2201.88 | 7837.87 | 0.63015 | 同上 |

- 非线性说明：1→2 吞吐仅 +5.3%（DB/锁/单写调度开始饱和），2→4 吞吐下降 31.9% 且 execute p50 翻倍（约 1.93x），e2e p95 增至 7.84s；4 执行进程出现资源争用与调度退化，未达到线性扩容。正确性在全部档位保持 0 错误/金额一致。

### 4.2 four

- 固定档（`four/w2-fixed.json`）：submit p50 489～517ms、queue p50 940～1088ms、execute p50 661ms、e2e p95 2707ms（轮1 2799ms）、吞吐 0.41355run/s；90/90 唯一、1200 行、72576.00、错误 0。
- 分轮 execute p50：652 / 641 / 680ms；e2e p95：2799 / 2671 / 2743ms；rps：0.3829 / 0.4177 / 0.4094。
- 扩容档（`four/w2-scale-{1,2,4}.json`）：

| 额外执行进程 | execute p50(ms) | e2e p95(ms) | 吞吐(run/s) | 正确性 |
|---|---|---|---|---|
| 1 | 727 | 3816 | 1.29925 | 90/90 唯一、金额一致、错误 0 |
| 2 | 852 | 5060 | 1.0958 | 同上 |
| 4 | 887 | 4040 | 1.25205 | 同上 |

- 非线性说明：1 执行进程档吞吐已达 1.30run/s，2/4 档未继续线性增长（1.10 / 1.25run/s，波动与单库写入/锁竞争/调度相关），execute p50 随进程数上升（727→852→887ms），e2e p95 在 2 档最高（5060ms）后回落；无锁冲突错误，正确性全部保持。四服务将执行与 Web/宿主隔离，固定档明显快于单体，但扩容仍受单库写入与锁竞争约束，未呈线性。

## 5. 100k 票与 W3 规则吞吐

### 5.1 monolith 100k（独立全新栈）

`monolith/large-result.json`、`summary.json` → `checks.large_100k`：

| 轮 | submit(ms) | queue(ms) | execute(ms) | e2e(ms) | 状态 | 行数/唯一收费行 | expected_total |
|---|---|---|---|---|---|---|---|
| 1 | 54965 | 56191 | 165211 | 255934 | COMPLETED | 100000/100000 | 6,048,000.00 |
| 2 | 54177 | 55313 | 155200 | 245280 | COMPLETED | 100000/100000 | 6,048,000.00 |
| 3 | 38125 | 38783 | 137209 | 206724 | COMPLETED | 100000/100000 | 6,048,000.00 |

execute p50 155200ms、e2e p50 245280ms；比例校验（1200 票期望×100000/1200=6,048,000.00）通过；导入与复算全程 0 错误；长同步提交走 host 直连（网关默认响应超时 15s 会 504，已记录为容量边界）。

### 5.2 four 100k（独立全新栈）

`four/large-result.json`、`summary.json` → `checks.large_100k`：

| 轮 | submit(ms) | queue(ms) | execute(ms) | e2e(ms) | 状态 | 行数/唯一收费行 | expected_total |
|---|---|---|---|---|---|---|---|
| 1 | 102731 | 103138 | 152108 | 287514 | COMPLETED | 100000/100000 | 6,048,000.00 |
| 2 | 81210 | 82118 | 168312 | 285759 | COMPLETED | 100000/100000 | 6,048,000.00 |
| 3 | 91954 | 92692 | 200032 | 331715 | COMPLETED | 100000/100000 | 6,048,000.00 |

execute p50 168312ms、e2e p50 287514ms；比例校验通过、错误 0。四服务 100k 种子导入确认（多表写入+源事实守卫）仍耗时约 24 分钟（非冻结阈值项），补齐 V5 索引后导入 run 与复算恢复同量级（3 轮 execute 152～200s；修复前首轮 29 分钟）；该确认耗时作为剩余容量瓶颈如实记录，未通过关闭守卫或降标准规避。

### 5.3 W3 规则吞吐

命令（根目录）：`.\mvnw.cmd -B -o test -pl legacy-host "-Dtest=BenchmarkTest" "-Daudit.performance=true" "-Daudit.testcontainers=false" "-Dsurefire.failIfNoSpecifiedTests=false"`；日志 `rules.log`，结果 `rules.json`（源文件 `reports/performance/rules.json`）。

| 票数 | 中位吞吐(rows/s) | 金额不变量错误 |
|---|---|---|
| 1000 | 42599 | 0 |
| 10000 | 83733 | 0 |
| 100000 | 161175 | 0 |

100000 票吞吐 161175 rows/s ≥ 90000 rows/s，金额不变量错误 0；结果文件含 Java/OS/CPU/maxHeap 信息。

## 6. 文档解析隔离（四服务）

`four/isolation-summary.json` 与 `four/isolation-*.json`、`four/busy-upload.json`：

| 场景 | 业务读 p95(ms) | p99(ms) | 错误 | 结算 | 关键证据 |
|---|---|---|---|---|---|
| normal | 102.84 | 137.77 | 0 | 成功 | 基线 |
| ocr_busy | 84.82 | 91.76 | 0 | 成功 | 上传 8 份 scanned.pdf 返回 7×503（单槽忙拒绝）+1×200（busy-upload.json）；相对基线无劣化 |
| model_timeout | 82.85 | 97.30 | 0 | 成功 | 模型调用仅本地 127.0.0.1:8799 hang-server（120s 挂起，无外发/无付费）；上传 4 份 normal.pdf 后 `document_task` 状态为 `READY,RUNNING`（已落任务、挂起不阻塞 Web）；恢复 document worker |
| worker_exit | 70.10 | 73.70 | 0 | 成功 | 停止 document 后上传 2 份 normal.pdf 均返回 503；恢复 document worker |

四场景结算均完成（CASHIER 到账 + REVIEWER 结案），无错误；相对正常基线 p95 劣化均≤50%（实际均低于基线）；模型关闭/超时不影响普通业务读与资金链路。

## 7. 资源、GC、数据库与瓶颈

### 7.1 资源与 GC（节选，完整见 `summary.json.snapshots`）

- monolith：host `-Xmx2g`；峰值 RSS 1.30GB（large 后）、1.04GB（large 前）、0.61GB（W1）、0.56GB（W2）；线程 71～80；GC 暂停累计 W2 0.381s/137 次、W1 0.102s/36 次、large 0.708s/102 次；host DB 连接 30、lockWaits 0、W1 rollbacks 209（业务 409/取消语义）；库大小：W2 后 1.17GB、large 后 1.43GB。
- four：峰值 RSS（`four/snapshot-*.json`）：audit web 1349MB（large 后）、audit-w0 490MB、document 451MB、dispute 335MB、host 595MB、identity 347MB、gateway 242MB；线程 54～84；GC 暂停：W2 后 audit 0.155s/70 次、host 0.088s/5、document 0.082s/2；W1 后 audit 0.131s/80、host 0.095s/13；large 后 audit 0.756s/54、host 0.052s/4、document 0.007s/2；DB 连接 host 30/audit 16、lockWaits 0、W1 audit rollbacks 209（业务 409/取消语义）；audit 库大小 W2 后 1125MB、large 后 1394MB。无 OOM、无连接耗尽、无未解释回滚。
- 文档隔离场景前后快照：`four/snapshot-iso-*-before/after.json`。

### 7.2 瓶颈与非线性

- W1：relation_detail 等读请求随并发/DB 数据量上升是 p50/p95 主要来源；`audit_run`/锁表累积会影响后续写路径（故 W1 在独立全新栈执行，避免 W2 90 轮数据抬升 relation_detail 延迟）。
- W2：execute 时间随 audit_run/锁表与执行进程数增长；4 执行进程下单体吞吐下降，四服务较平滑但 4 档仍饱和。
- 100k：导入确认（10 万行多表写入+源事实守卫）与复算（20 个 5000 行分块）为主要耗时；长同步提交超过网关 15s 响应超时，需走直连或调整容量规划；四服务补齐宿主性能索引后 100k 复算恢复同量级（见 §8 修复 6），导入确认仍约 24 分钟。
- 内存：所有 JVM `-Xmx2g` 内完成，无 OOM；host 峰值 RSS 1.30GB。

## 8. 本轮发现与最小修复

1. **DB 容器 shm 未对齐冻结预算**：W2 固定稳态 execute p50 1588～1635ms >1300ms，全部阶段约 2x 慢；核对 V3-00 资源预算发现 harness Postgres 容器未设 `--shm-size=1g`（默认 64MiB）。对齐后同负载 execute p50 863～1053ms，阈值通过；不改阈值/负载/数据。改动：`scripts/v3/V3Harness.psm1`。
2. **audit-service multipart 限额**：四服务 100k 票预览返回 503，audit 日志 `FileSizeLimitExceededException`（默认 1MiB）。补 `spring.servlet.multipart.max-file-size=20MB`、`max-request-size=52MB`（与宿主一致）。改动：`services/audit-service/src/main/resources/application.properties`。
3. **宿主同步等待 audit 超时**：四服务 100k 票导入约 124s 返回 503（`AuditServiceClient` 固定 120s）。改为属性 `audit.remote.timeout-ms`（默认仍 120000ms，生产默认语义不变），性能 harness 四服务栈设置 `AUDIT_REMOTE_TIMEOUT_MS=3600000`；bench 客户端 multipart/等待上限放宽至 3600s/1800s。改动：`legacy-host/.../AuditServiceClient.java`、`legacy-host/.../application.properties`、`scripts/v3/Performance-Check.ps1`、`scripts/v3/bench-v3.mjs`。影响评估：默认值不变，单体拓扑证据不受影响（单体路径不加载 audit-service 且使用默认 120s）。
4. **audit JDBC 批处理重写**：四服务 100k 票导入 13.9min 仍逐行 INSERT；audit 数据源 URL 缺 `reWriteBatchedInserts=true`（宿主已有）。默认 URL 与 harness `AUDIT_DB_URL` 补该参数。改动：audit `application.properties`、`V3Harness.psm1`。
5. **预编译语句通用计划退化**：补齐批处理后活跃查询 `tracking_normalized in (500 params)` 单次数秒～182s；复现 force_generic_plan 下只用 `(space,carrier)` 索引过滤 100k 行（419ms/批）。audit 数据源 URL 追加 `prepareThreshold=0`（参数化不变，逐次自定义计划命中唯一索引）。改动：audit `application.properties`、`V3Harness.psm1`。
6. **audit 独立 V2 遗漏宿主性能索引**：四服务 100k 导入确认约 24min、导入 run 约 19min、首轮复算 29min/轮（单体 2.5～4min/轮）；PG 活跃查询显示分块按 `charge_revision.shipment_id` 取行并逐行 `exists(input_charge ... charge_revision_id=...)` 全表扫描。新增 `services/audit-service/src/main/resources/db/migration/V5__audit_performance_indexes.sql`，补齐宿主 V26/V27/V30/V32/V33 索引（`charge_revision_shipment`、`parcel_shipment_rating`、`charge_adjustment_shipment`、`charge_line_external`、`assessment_expected`、`charge_finding_assessment`、`input_charge_revision`），不改表/业务。

失败尝试与中间证据均保留在工作卡“白名单外修复记录”及 `work/v3-06-c/` 调试脚本中；未修改任何冻结阈值、未删除失败轮次、未降低验收标准。

## 9. 证据与可复现命令

- 拓扑 monolith：`pwsh -NoProfile -File scripts/v3/Performance-Check.ps1 -Topology monolith -Stamp 20261227T215220Z`（W2 栈 A → 清理 → W1 栈 B → 清理 → 100k 栈 C）。
- 拓扑 four：同命令 `-Topology four`（W2 栈 A → 文档隔离 → W1 栈 B → 100k 栈 C）。
- W3：见 §5.3 命令；证据 `rules.json`、`rules.log`。
- 证据文件：各拓扑 `summary.json`、`w1-result.json`、`w2-fixed.json`、`w2-scale-{1,2,4}.json`、`large-result.json`、`snapshot-*.json`、日志 `*.log`；四服务另含 `isolation-summary.json`、`isolation-*.json`、`busy-upload.json`；根目录 `rules.json`、`rules.log`。
- 离线回归：`$env:DOCKER_HOST='tcp://127.0.0.1:2375'; .\mvnw.cmd -B -o clean verify "-Daudit.testcontainers=true"` → BUILD SUCCESS，323 测试 0 失败 0 错误 8 跳过（host 206、document 33、identity 14、audit 39、dispute 25、gateway 6），`verify.exit=0`，日志 `verify.log`；版本锁 `version-lock.json`（实现提交 `2606c28`，755 文件源码树 `2d4dda69…`）。
- C 实现提交 `2606c28`（8 文件：`Performance-Check.ps1`、`bench-v3.mjs`、`hang-server.mjs`、`V3Harness.psm1`、audit `application.properties`、audit `V5__audit_performance_indexes.sql`、host `application.properties`、`AuditServiceClient.java`）；C 文档与台账随后本地提交，未 push。

## 10. 未覆盖/后续

- 生产级 100k 同步导入/提交超过网关 15s 响应超时：本轮 100k 走宿主直连并记录为容量边界；是否调整网关超时或改为异步提交留待后续容量决策（未改默认配置）。
- 100k 四服务导入确认耗时仍显著（源事实守卫逐行资源推导与锁表写入）；本轮已补齐缺失索引消除复算 O(n²)，确认阶段耗时在报告 §5.2 如实记录，不纳入冻结阈值。
- 阶段 06-09（V3-06-D）最终交付复核、证据摘要/哈希、演示脚本说明与最终交接待执行。
