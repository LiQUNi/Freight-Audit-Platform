# V3-06-C 工作卡（06-06 性能与容量）

## 1. 授权与范围

- 用户授权：2026-12-27 原文“完整授权06阶段，完整完成06所有后才能停止”；V3-06 A→B→C→D 顺序实施，含门禁后本地提交；不含 push/merge/tag/release/部署用户 8086/8087 实例/真实外发/付费模型调用/真实退款。
- 阶段/批次：V3-06-C（06-06），实施与验证完成，READY_TO_COMMIT（汇总两拓扑 allPassed=true；W3 通过）。
- base HEAD：`79612bd`（B 文档提交）；分支 `v3/microservices`。
- 允许路径：`scripts/v3/Performance-Check.ps1`、`scripts/v3/bench-v3.mjs`、`scripts/v3/hang-server.mjs`、`scripts/v3/V3Harness.psm1`（对齐冻结资源预算 DB shm=1g、audit JDBC URL 参数）、`services/audit-service/src/main/resources/application.properties`（multipart 限额、JDBC URL）、`services/audit-service/src/main/resources/db/migration/V5__audit_performance_indexes.sql`（补齐宿主性能索引）、`legacy-host/src/main/resources/application.properties`（audit.remote.timeout-ms 默认不变）、`legacy-host/src/main/java/com/example/freightaudit/auditremote/AuditServiceClient.java`（可配置超时）、`docs/v3/evidence/V3-06-C-*.md`、`docs/v3/ledger.md`；证据 `reports/v3-microservices/V3-06/C/<stamp>/`；临时文件 `work/v3-06-c/`。
- 禁止：修改 V3-00 冻结阈值、删除失败轮次、改 8086/8087、真实外发/付费模型/真实退款、push/merge/tag/release。

## 1.1 白名单外修复记录

1. **失败断言**：W2 固定预算稳态 execute p50 实测 1588～1635ms > 冻结 1300ms；同一环境 W1/W2 所有阶段均约 2x 慢。核对 V3-00 资源预算发现隔离 harness 的 Postgres 容器未设置 `--shm-size=1g`（默认 64MiB）；对齐预算后同负载 execute p50 降至 863～1053ms，阈值通过。→ 最小修复：`V3Harness.psm1` Postgres 容器加 `--shm-size=1g`，不改阈值/负载/数据。
2. **失败断言**：四服务 100k 票导入 `POST /api/relations/preview` 返回 503，audit 日志 `FileSizeLimitExceededException: The field warehouse exceeds its maximum permitted size of 1048576 bytes`。→ 调用链：host `relations/preview|import` → `AuditServiceClient.multipart` → audit-service 默认 1MiB multipart 限额；宿主/文档服务均显式 20MB/52MB。→ 必要性：四服务拓扑 100k 票（spec 要求每拓扑 ≥3 次）必须可导入。→ 最小范围：audit-service `application.properties` 增加 `spring.servlet.multipart.max-file-size=20MB`、`max-request-size=52MB`（与宿主一致），不改业务逻辑。→ 补测：重打包 audit-service 后重跑四服务全量（W2/W1/隔离/100k）。
3. **失败断言**：补齐 multipart 后四服务 100k 票 `POST /api/relations/import` 约 124s 返回 503（audit 日志无错误，宿主客户端 120s 超时）。→ 调用链：host `AuditServiceClient.raw` 固定 `Duration.ofSeconds(120)` 同步等待 audit 导入 100k 行。→ 必要性：100k 票四服务导入真实耗时可超过 120s。→ 最小范围：`AuditServiceClient` 超时改为属性 `audit.remote.timeout-ms`（默认仍 120000ms，生产默认语义不变）；性能 harness 四服务栈设置 `AUDIT_REMOTE_TIMEOUT_MS=3600000`（bench multipart/等待超时同步放宽至 3600s/1800s，仅测试客户端等待上限）。→ 补测：重打包 host 后重跑四服务全量；默认值不变，单体拓扑证据不受影响（影响评估记录于报告）。
4. **失败断言**：放宽客户端超时后四服务 100k 票 `relations/import` 仍超过 900s（audit 事务 13.9min 仍在逐行 `insert into parcel_shipment_revision`，PG 统计活跃查询为单行 INSERT）。→ 调用链：audit-service 数据源 URL 无 `reWriteBatchedInserts=true`（宿主 `DATABASE_URL` 已带该参数），`jdbc.batchUpdate` 退化为逐行语句，每次触发语句级 `reconciliation_source_guard`/`audit_assert_reconciliation_writable`，100k 行放大为 100k 次触发器与锁检查。→ 必要性：四服务 100k 票导入/复算必须可用且与单体同口径。→ 最小范围：`audit-service/application.properties` 默认 URL 增加 `?reWriteBatchedInserts=true`；`V3Harness.psm1` 的 `Start-V3Audit` 将 `AUDIT_DB_URL` 设为同样参数（JDBC 批处理重写，不改 SQL/业务）。→ 补测：重打包 audit-service 后四服务 100k 诊断与全量重跑。
5. **失败断言（4 的续因）**：批处理重写后导入仍超 900s，PG 活跃查询显示 `tracking_normalized in (500 params)` 单次耗时数秒至 182s。→ 复现：新建未 ANALYZE 表、force_generic_plan 执行同一 500 参数 `= any($3)` 查询，计划只用 `(space,carrier)` 索引并过滤 100k 行（419ms/批，200 批随未提交行增长放大）。→ 最小范围：audit 数据源 URL 追加 `prepareThreshold=0`（禁用服务端预编译语句以逐次自定义计划命中 `(space,carrier,tracking_normalized)` 唯一索引；参数化不变，不改 SQL/业务）；仍保留 `reWriteBatchedInserts=true`。→ 补测：重打包 audit-service 后四服务 100k 诊断与全量重跑。
6. **失败断言**：四服务 100k 票导入确认耗时约 24 分钟、导入 run 约 19 分钟、首轮复算 100k 进度 33k/577s（约 29 分钟/轮），而单体同负载为 2.5～4 分钟/轮；PG 活跃查询显示分块查询按 `charge_revision.shipment_id` 取行并逐行 `exists(input_charge ... charge_revision_id=...)`。→ 根因：audit 独立 V2 合并模式遗漏宿主 V26/V27/V30/V32/V33 性能索引（`charge_revision(space,shipment_id)`、`input_charge(space,charge_revision_id) include(input_revision_id)` 等），分块退化为全表扫描 O(n²)。→ 最小范围：新增 `services/audit-service/src/main/resources/db/migration/V5__audit_performance_indexes.sql`（仅补上述宿主已有索引，不改表/业务）。→ 补测：重打包 audit-service 后重跑四服务全量（W2/W1/隔离/100k）。

## 2. 输入与不变量

- 依据：`docs/v3/evidence/V3-00-performance-profile.md`（唯一口径）、`docs/v3/phases/V3-06-delivery/{spec.md,plan.md}`、`docs/v3/validation.md` §3。
- 冻结阈值（不得放宽）：W1 错误率 0、p50≤67ms、p95≤3494ms、recalc e2e p95≤5222ms、吞吐≥8.8 ops/s；W2 稳态 execute p50≤1300ms、e2e p95≤5375ms（轮1≤13077ms）、完成吞吐≥0.20 run/s；W3 100k 票吞吐≥90000 rows/s 且金额不变量 0 错误；应用 `-Xmx2g`；DB 容器 shm/资源不变；扩容实验与固定预算分开报告。
- 工作负载：W1 在线混合多租户（8 worker、每轮 1200 ops、3 轮、预热 16 不计样本，冻结比例×10，含共享/独立输入两组，409 单列业务冲突）；W2 1200 票复算（1/2/4 执行进程，3 轮×30 完整运行/轮/拓扑，submit/queue/execute/e2e、取消耗时、旧发布可见性）；100k 票复算（每拓扑≥3 次）；文档隔离（正常/OCR 繁忙/模型超时/worker 退出，独立查询/人工核验/核销 P95/P99/错误/CPU/RSS/GC/连接/DB 锁）；W3 规则吞吐（`BenchmarkTest -Daudit.performance=true`）。
- 拓扑：单体过渡宿主（host 本地 document/audit/dispute 路径，identity 服务为两拓扑共同认证前置）+ 四服务（identity/document/audit/dispute + host）。同数据/种子/机器/同一入口（host 端口）；每 JVM `-Xmx2g`。固定预算实验：单进程/单 worker；扩容实验：四服务额外 audit worker 进程（1/2/4 进程，每进程固定 2 线程池）与单体额外 host 执行进程，分别报告。

## 3. 入口与证据

- 脚本：`scripts/v3/Performance-Check.ps1 -Topology monolith|four -Stamp <stamp>`；Node 客户端 `scripts/v3/bench-v3.mjs`；W3 `BenchmarkTest`。
- 证据目录：`reports/v3-microservices/V3-06/C/20261227T215220Z/{monolith,four}/`（`w1-result.json`、`w2-fixed.json`、`w2-scale-{1,2,4}.json`、`w2-result.json`、`large-result.json`、`isolation-summary.json`、`isolation-*.json`、`busy-upload.json`、`snapshot-*.json`、`summary.json`、日志 `*.log`）、根目录 `rules.json`/`rules.log`。
- 原始数据全部保留（含失败/错误/业务冲突与每轮分位 nearest-rank）；不隐藏轮 1 冷启动。

## 4. 风险与退出条件

- 风险：本机与其他进程共享、DB 容器无 CPU/内存限额；多进程执行者与 Rabbit/HTTP 差异；100k 导入耗时；文档模型超时以本地 loopback 悬挂 stub 模拟（无付费调用），仅证明隔离不证明模型准确率/成本。
- 退出条件：两拓扑 3 轮原始数据与分位齐全；1/2/4 worker 结果齐全；100k 每拓扑≥3 次；文档隔离四场景齐全；W3 运行；冻结阈值逐项判定（未达如实 FAILED/BLOCKED 并定位，不改阈值）；证据与源码/提交一致；更新 ledger §13、报告并逐文件本地提交。

## 5. 实际结果摘要（20261227T215220Z）

- monolith `summary.json`：`allPassed=true`；W1 p50 49.50ms/p95 3261.67ms/recalc 4293.82ms/16.72ops/s/错误 0/取消 300/300；W2 fixed execute p50 1052.66ms/e2e p95 4016.26ms/0.3204run/s/90 唯一/72576.00；scale 1/2/4 吞吐 0.8792/0.9257/0.63015（正确性全过）；100k 3/3 COMPLETED、execute p50 155200ms、6048000.00。
- four `summary.json`：`allPassed=true`；W1 p50 62.18ms/p95 3248.92ms/recalc 4288.87ms/16.62ops/s/错误 0/取消 300/300；W2 fixed execute p50 661ms/e2e p95 2707ms/0.41355run/s/90 唯一/72576.00；scale 1/2/4 吞吐 1.29925/1.0958/1.25205（正确性全过）；100k 3/3 COMPLETED、execute p50 168312ms、6048000.00；隔离 normal/ocr_busy/model_timeout/worker_exit 全过（p95 102.84/84.82/82.85/70.10ms，错误 0，结算成功，OCR 忙 7×503+1×200，worker 退出 2×503，模型挂起仅本地桩）。
- W3 `rules.json`：1000 42599 rows/s、10000 83733、100000 161175≥90000，金额不变量错误 0。
- 修复 1～6 均已重打包并按影响重跑；四服务最终全量使用修复后 audit-service（V5 迁移 Flyway=1,2,3,4,5）；单体证据生成于修复 2～6 之前，但单体路径不加载 audit-service/audit 迁移，host 改动仅新增默认 120000ms 的超时属性，影响评估为无行为变化（详见报告 §8）。
- 剩余容量瓶颈：100k 四服务导入确认约 24 分钟（非冻结阈值项）；100k 同步提交超网关 15s（走 host 直连，已记录）；4 执行进程扩容饱和/非线性（两拓扑如实记录）。
