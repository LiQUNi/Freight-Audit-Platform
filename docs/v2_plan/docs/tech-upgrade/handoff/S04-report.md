# S04 最终整体验收与交付报告

## 1 授权、基线与最终锁定

- 授权：用户本次明确授权完整 **S04**，严格按 `docs/v2_plan/docs/tech-upgrade/06-final-verification.md`；不新增技术栈或业务功能，不进入后续阶段。
- 分支/HEAD：`main`；base HEAD `a51eb1bfb6fe0d1b5e3fccbe413d5c219a9970e5`（tree `b2e155e1520d82870ee677bde0e113c5e3f8b9f6`）。生产源码、迁移、POM、Compose 与 HEAD 完全一致；S04 仅新增/修改验收脚本与升级文档。
- 工作区保护：用户已有的 `AGENTS.md` 修改与 `v2_plan/`→`docs/v2_plan/` 迁移保持未提交、未暂存，未 stash/reset/提交；未自动 push/merge/amend。
- 最终 JAR：`target/freight-audit-platform-1.0.0.jar`，SHA-256 `D22DA63BE816026823EE00DCAA676171DE5D9D93D642FB02B57DA5DB0EDCE3E6`；`target/java-freight-audit-1.0.0.jar` 同 SHA，供预览/Compose 使用。
- 最终镜像：`java-freight-audit:s02d` `sha256:5d37ec94313d478f1e29bdd6b61a6be5bfb409009c6f9afedafcd938e11e29a2`；`java-freight-audit:s03` `sha256:3efd9a73035c92e92e89c2d36cdbe99e17155a55ab43694b3c651cd06b1b99ed`。
- 迁移/配置：Flyway V1～V49（未编辑任何已发布迁移），49 个迁移文件清单 SHA-256 `E0CAFC4F26EE668C561778EB510B8C6642D13593268190395B76AAB9AAD57E9A`；`pom.xml`、`application.properties`、`.env.example`、`compose.s02-d.yml`、`compose.s03.yml`、`Dockerfile.jar` 指纹见 `reports/tech-upgrade/S04/20261218124837/lock.json`；依赖树 `dependency-tree.log`。
- 证据根目录（ignored）：`reports/tech-upgrade/S04/20261218124837/`。

## 2 各阶段业务问题、实现位置与选型依据

- **S01（MyBatis 混合持久层）**：解决案件/合同/列表动态筛选、稳定分页和 DTO 映射的维护与 SQL 可控问题；只在指定读模型使用 MyBatis，保留 JDBC 的写入、批处理、行锁、租约和检查点，共用受租户保护的 DataSource 与事务管理器，保持 FORCE RLS。未全量替换 JDBC、未迁移 MySQL、未引入 H2。回滚验证使用 S01-C（MyBatis 时代）旧 JAR 在隔离备份上运行成功（见 §7）。
- **S02（异步复算与 RabbitMQ）**：解决同步复算阻塞请求、长事务和故障丢任务问题；以数据库持久 `audit_run`/dispatch/outbox 为任务权威，执行令牌/租约/fencing 保证单执行者，500 票分块与检查点原子提交，RabbitMQ quorum queue + publisher confirm/return + 幂等消费收敛至少一次投递；同 JAR 支持 `all|web|worker`，DB 模式可独立运行。未引入 Redis，不宣称 exactly-once 或高可用。
- **S03（Redis 收益决策与共享模型配额）**：业务采样证明可缓存统计仅 1 条、0.238ms、占 SQL 时间 1.05%，未达门槛，缓存分支按 ADR-S03-01 **NOT_NEEDED** 不引入；两独立 JVM 配额反例证明共享配额 **GO**，以 Redis Lua 原子校验 global(150)/session(5)/IP(20)/冷却，HMAC 摘要保存 session/IP，V49 控制标记处理当日数据丢失，shared 故障 fail-closed，默认 `local` 不依赖 Redis。未新增企业收费/额度政策。
- **S04（最终验收）**：不新增业务功能，新增 4 个只读/隔离验收脚本（`verify-s04-migrations.mjs`、`benchmark-s04-mixed.mjs`、`audit-s04-observability-security.mjs`、`verify-s04-rollback.mjs`），并仅将 `scripts/isolated.mjs`、`r4-isolated.mjs`、`accept-s02-input-guard.mjs`、`accept-s02-async-workflow.mjs` 的已支持任务白名单扩展为 `S04`。无业务源码修改。

## 3 API / SQL / 状态不变量

- 身份/权限：服务端认证与授权；企业/个人空间隔离；保留 CSRF、分权、自审拦截、撤权即失效；请求参数/消息/缓存 key 不成为授权来源。
- 数据库：PostgreSQL 16 权威源；FORCE RLS、复合外键、runtime 角色非 owner/non-superuser/NOBYPASSRLS；连接池/异步线程/缓存不跨租户。Fresh DB 检查：50 张含 `space` 表、56 条策略、62 个复合 FK；3 个目录表按设计不启用 RLS，5 个身份/告警表按设计不 FORCE（runtime 仍受策略约束），其余业务表强制 RLS；`audit_quota_day` 全局控制表强制 RLS。
- 金额/规则：BigDecimal、显式合同版本、交运日期、币种/精度/舍入口径不变；不跨币种相加；规则输入/结果摘要可复算一致。
- 批次/发布：500 票分块内结果与检查点同事务；执行权/fencing；终态不可复活；取消/失败/中断不发布半批；已发布旧结果在新批完成前可见；已确认记录重跑不清空。
- 配额：`local` 默认；`shared` 必须显式配置密钥/Redis；Redis 不可用、策略错误、数据丢失均 fail-closed 返回配额不可用，不静默回落每实例；Redis AOF 重启保留计数。
- 文件/安全：上传类型/大小/原件保留；CSV 防公式注入；HTML 防注入；下载鉴权；日志/指标不泄漏密钥、会话、合同/模型原文；消息不携带敏感原件。

## 4 实际测试结果与证据索引

所有测试均为本机隔离环境（PG `audit-r4-preview-pg` 55441、RabbitMQ 56796、Redis 56379、Compose 独立项目/卷）；未触碰用户 8086/8087 实例或其数据库；未执行真实外部模型/真实退款/外发。

### 4.1 最终构建与全量回归（FINAL-02 / BASE-02）
- 命令：`.\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"`（沙箱外，需访问 Docker named pipe）。
- 结果：exit 0；**162 tests / 0 failures / 0 errors / 8 skipped / BUILD SUCCESS**；JAR SHA `D22DA6…E3E6`。
- 8 项跳过均为既有门控，不计 PASS：`ApplicationFlowTest.capacityWithDatabaseAndConcurrentPaging`、`BenchmarkTest.batchRuleThroughput`、`HoldoutDocumentEvalTest.frozenHoldoutLayers`、`ReconciliationRunTest.largeImportsStayWithinBoundedChunks`、`LiveDocumentFlowTest.ordinaryOwnerPdfToDisputeAndRefund`、`LiveHoldoutTest.frozenPdfLayoutsAndInjection`、`LiveModelTest.paidModelSmokeCheck`、`MixedPersistencePerformanceTest.mapperQueriesStayWithinTenPercentOfLegacyJdbc`。
- 证据：`test-results/verify.log`、`test-results/verify-exit.txt`、`test-results/surefire/`（48 suites）。

### 4.2 Fresh DB 全迁移与 V34 备份升级（FINAL-01 / BASE-01）
- 脚本：`node scripts/verify-s04-migrations.mjs` → exit 0。
- Fresh DB `audit_s04_fresh`：V1～V49 共 49 个迁移全部成功、0 失败；50 张含 space 表、56 策略、62 复合 FK；仅 3 个 bootstrap 合成账号，无空壳业务数据；runtime 角色 `super=false/bypassrls=false/createdb=false/createrole=false/owns=0`；直连 runtime 跨租户查询 0 行、同租户 1 行；DDL 被拒绝（`permission denied for schema public`）。
- V34 升级：用 S01-C 基线 JAR（SHA `E948448945248D4319E111BAF71FC780563DBB330B08E048D6251392E9EBFB4B`）创建合成 V34 库（53 张表，含普通账号/合同/输入/批次/案件数据）；`pg_dump` 备份 `db/v34-synthetic.dump` SHA `A2EC62ABE206F65F5D856E9E22AB2BD06CDDDE90495BA794B20C343DD7593DBC`；恢复到新库后 V34→V49 升级成功；V34 原有 53 表在备份/恢复/升级前后行数与逐表摘要完全一致；新增 5 表（`reconciliation_dispatch`、`reconciliation_dispatch_capacity`、`reconciliation_outbox`、`reconciliation_resource_lock`、`audit_quota_day`）均为 0 行；`audit_run` 新增 4 列存在；升级后 RLS/FK/角色检查通过。
- 证据：`db/migration-verification.json`、`db/v34-synthetic.dump`、`work/s04/*.log`（ignored 诊断）。

### 4.3 普通账号真实浏览器闭环（FINAL-02 / BASE-03～BASE-07）
- 最终 JAR 隔离预览 8096（Rabbit 模式、无模型密钥），14 组普通账号脚本全部 exit 0，总耗时约 239.7s：
  `accept-s02-input-guard`、`accept-s02-async-workflow`、`accept-r4-relations-workflow`、`accept-r4-contract-workflow`、`accept-r4-documents-workflow`、`accept-r4-xlsx-attachment`、`accept-r4-adjustments-workflow`、`accept-r4-cases-workflow`、`accept-r4-images-workflow`、`accept-r4-statement-bill`、`accept-r4-security-matrix`、`accept-r4-page-overflow`、`accept-r4-alerts`、`accept-r4-run-recovery`。
- 覆盖：注册/工作空间/分权、合同上传/证据/送审/退回/复核/发布、预览/确认、异步运行/取消/续算、补收/冲销/重复收费、建案/分配/自审拦截/回执/回款/冲销/结案、统计/告警/追踪、A/B 跨租户与撤权/CSRF、1366/390 无溢出、原件访问。告警套件记录失败告警→收件箱→确认→解决→业务编号追踪→VIEWER 只读，输出 `browser/accept-r4-alerts/browser.json`（合成数据，JAR SHA `D22DA6…`，commit `a51eb1b`）。
- 证据：`browser/summary.json`、`browser/*.log`、`browser/<suite>/`（截图与 JSON）。

### 4.4 混合故障、集群与 Compose（FINAL-03 / FINAL-05）
- S02-D 多进程集群：`node scripts/accept-s02d-cluster.mjs` → exit 0，**16/16 PASS**，耗时 888.3s；场景：role-isolation、commit-before-publish、confirm-before-sent、complete-before-ack、active-lease-not-stolen、lease-expiry-old-token、mid-chunk-kill、after-chunk2-kill、cancel-final-publish-race、revoke-mid-execution、broker-restart-persist、db-pause-recovery、consumer-timeout、malicious-dlq、tenant-load-metrics、mode-rollback。证据：`faults/s02d-cluster-summary.json`、`faults/s02d-cluster.log`（原始输出 `reports/tech-upgrade/S02-D/20261218131637/cluster/`）。
- S02-D Compose：`node scripts/verify-s02d-compose.mjs` → exit 0（82.9s）；migrate 成功退出、仅 runtime 角色、broker 断开时查询 200 且 outbox PENDING、恢复后 COMPLETED/SENT。证据：`faults/s02d-compose-verification.json`。
- S03-C 两 JVM 共享配额：`node scripts/accept-s03c-quota.mjs` → exit 0（131s），16 场景全部通过，JAR SHA `D22DA6…`：160 并发恰 150 允许/10 拒绝且 fake model 150、IP 20+伪造 XFF 无效、冷却/模型失败仍计数/超时 fake 0、Redis down/策略/AOF/内存拒绝 fail-closed、AOF 重启保留、DEL 数据丢失当日阻断、PDF 原件 fallback 字节一致、指标/日志隐私、local 无 Redis、缺密钥/非法模式。证据：`faults/s03c-quota-acceptance.json`。
- S03 Compose 双实例：`node scripts/verify-s03-compose.mjs` → exit 0（92.9s）；migrationSucceeded、runtimeRoleOnly、redisPersistenceConfig、twoContainersShareQuota、redisFaultFailClosed、redisRecoveryKeepsCount、explicitLocalRollback、volumesRetained 全部 true。证据：`faults/s03-compose-verification.json`。
- 组件未实现说明：缓存按 ADR-S03-01 未引入，Redis cache down 场景为 **N/A**（不伪造测试）；共享配额 down 已按 fail-closed 实测，人工录入/复算不依赖 Redis。

### 4.5 混合并发性能（FINAL-04）
- 脚本：`node scripts/benchmark-s04-mixed.mjs`；8 个独立租户/8 并发 worker，3 轮，每轮 120 操作（每 worker 15），共 **360 样本**，16 次预热不计；seed `20261218`；固定比例：查询 60%（relation_list 18、relation_detail 18、contract_list 12、case_list 12、alerts_list 6、eligible_list 6/120）、复算 14、取消 10、合同发布 12、建案并送审 12；每租户独立合同/输入，避免共享资源锁竞争。原始样本全部保留在 `performance/mixed-benchmark.json`。
- 结果：**0 错误**（errorRate 0）；取消 30/30 提交并全部终态 `CANCELLED`；复算 42/42 `COMPLETED`；案件 36/36 创建并送审；合同 36/36 发布；逐轮吞吐/P50/P95/P99：

| 轮次 | 耗时(s) | 吞吐(op/s) | P50(ms) | P95(ms) | P99(ms) | 错误率 |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 4.47 | 26.86 | 54.6 | 924.6 | 1213.3 | 0 |
| 2 | 8.18 | 14.66 | 47.5 | 921.8 | 5659.6 | 0 |
| 3 | 10.02 | 11.98 | 48.0 | 1058.2 | 6690.2 | 0 |
| 总体 | — | — | 49.5 | 1016.7 | 5659.6 | 0 |

- 复算端到端（含排队+实际执行，单列不冒充提交）：P50 924.6ms、P95 6064.7ms、P99 6797.5ms；取消 API P95 40.8ms。按类型 P95：relation_list 35.3、relation_detail 109.7、contract_list 31.4、case_list 30.9、alerts_list 25.0、eligible_list 59.7、contract_publish 173.2、case_create_submit 147.5、cancel 814.9、recalc 6064.7ms（recalc 端到端口径）。证据：`performance/mixed-benchmark.json`、`performance/mixed-benchmark.log`。
- 历史对照保留：R4-06-04 单批含库 113.8s 对 ≤60s **未达**独立保留；历史 10 万票/10 万收费行/50 并发/P95 266.2ms 仅引用原报告，不与本轮 360 混合样本混比；不宣称 QPS/生产性能/客户收益。

### 4.6 可观测性与安全（FINAL-05 / BASE-10）
- 脚本：`node scripts/audit-s04-observability-security.mjs` → exit 0。
- `/health`：`status=healthy, database=up, scheduling=ready, model_available=false, quota=local`（预览单进程 `role=all, mode=rabbit`）；`/actuator/health` UP。
- Prometheus：18 项关键指标族全部存在（`hikaricp_connections_active`、`audit_reconciliation_*`、`audit_quota_calls` 等）；真实普通账号无密钥提取触发 503，`audit_quota_calls_total` 0→1；指标标签键/值不含租户、space、用户、session、合同、token、UUID 等高基数/PII；`code_namespace` 为 JVM 指标合法标签。
- 业务事件/告警：数据库真实 `audit_event` 13,205 条、动作涵盖告警/批次/合同/案件/退款等；`audit_alert` 66 条（OPEN 50、ACKNOWLEDGED 1、RESOLVED 15），来自最终 JAR 验收（含告警浏览器套件）；outbox SENT 883、dispatch DONE 872、run COMPLETED 1183 / CANCELLED 106（最终构建验收累积数据，合成）。
- 泄漏扫描：25 个已知密钥/凭据值在 tracked Git 文件与预览日志（app/error/bootstrap）中 0 命中；日志无 `JSESSIONID`、`Authorization: Basic`、DeepSeek key、`sk-*`、私钥、`raw_text`/prompt 原文模式；仓库未跟踪凭据文件；`git diff HEAD -- src fixtures pom.xml Dockerfile.jar compose.s02-d.yml compose.s03.yml` 为空；冻结源文件与历史评测未改动（`fixtures/r4` 不在当前 tracked 树，历史冻结样本位于 ignored `reports/r4` 与原证据，未修改）。
- 证据：`security/observability-security.json`、`security/preview-app.log`、`security/preview-state.json`。

### 4.7 隔离备份与回滚演练（FINAL-05 / FINAL-06）
- 脚本：`node scripts/verify-s04-rollback.mjs` → exit 0（133.8s）。
- DB 备份：隔离 Compose `audit_s03` `pg_dump -Fc` → `rollback/audit_s03-v49.dump`，SHA `D7C028714298E0D1E1E0C6B2380A6B07C1B68B4F123BEF817B432436DF9D44F2`；schema history 49 条、0 失败、max V49；恢复到隔离 `audit_s04_rollback_restore` 后历史与关键表计数完全一致；记录恢复命令 `docker exec <pg> pg_restore -U freight -d audit_s04_rollback_restore --exit-on-error /tmp/s04-rollback-restore.dump`。
- MQ 回退：停 worker 后提交复算，outbox SENT、run QUEUED、dispatch READY，Rabbit 队列 ready=1/unacked=0；停 web/web2 后队列仍 ready=1（未 purge）；以 `RECONCILIATION_MODE=db, AUDIT_ROLE=all, MODEL_QUOTA_MODE=local` 启动回退容器，持久任务在 DB 模式 COMPLETED，队列仍 ready=1；原队列未清理、未删表。活跃租约/未确认消息恢复另由 S02-D 集群 `active-lease-not-stolen`、`lease-expiry-old-token`、`mid-chunk-kill`、`after-chunk2-kill`、`consumer-timeout` 覆盖；本次回退切换前记录 leaseOwner/leaseExpires 均为空。
- Redis 配额回退：shared 模式真实配额计数递增；停 Redis 后 `/health` `quota=degraded`，两实例均返回“模型配额服务暂不可用”而非回落 local；重启后 `quota=ready` 且 AOF 保留计数；显式 local 回退容器返回模型配置 503 而非配额错误，Redis 计数不变；`audit_quota_day` 保留当日控制行。缓存禁用 N/A（ADR-S03-01）。
- 应用版本回滚：S01-C 旧 JAR（MyBatis 时代，SHA `E948448945248D4319E111BAF71FC780563DBB330B08E048D6251392E9EBFB4B`）在隔离恢复的 V34 备份上 `/health`、admin 登录、`/api/relations` 与 `/api/tariffs` 均 200；对 V49 增量 schema 的兼容探测亦通过（`appRollbackV49Probe.status=PASSED`），但正式回滚仍按隔离备份恢复流程，不覆盖正式数据。
- 保留卷：`freight-audit-s03_s03-pg-data`、`s03-rabbit-data`、`s03-redis-data` 保留；Compose `down` 不删卷；未执行 purge/删表/破坏性清理；未操作 8086/8087。

## 5 失败、修正与未验项

- 验收脚本调试期失败（非产品源码改动）：
  1. 首次全量 verify 在沙箱内无法访问 Docker named pipe，Testcontainers 失败；按环境约束在沙箱外复跑成功（最终日志保留）。
  2. 首次混合并发基准因多 worker 共用合同版本/同租户提交互斥出现 409（业务锁语义）及一次重试恢复的瞬时 SQL 异常；按真实多租户场景改为 8 个独立租户、独立合同/输入后 0 错误，未修改业务锁/规则。
  3. 迁移验收脚本初期对 RLS 例外表、V34 列摘要口径和 runtime 角色查询有误，修正验收断言后通过；未放宽产品安全约束。
  4. 安全审计初期对 JVM 标签 `code_namespace` 的关键字匹配过宽、Actuator 健康检查误带旧 Basic 凭据，修正审计脚本后通过。
- 未验/阻塞：**IDEA GUI 启动按钮未操作**——当前 Agent 无桌面 GUI 自动化环境，按规格标记 **BLOCKED**，未伪造截图；JVM 启动（隔离预览与 Compose 容器）与 Compose 双实例已实测。**LIVE 实时模型评测未执行**（无外部模型密钥/授权），不计 PASS。缓存收益分支按 ADR-S03-01 **NOT_NEEDED**，无 Redis cache 测试（N/A）。
- 已知限制：RabbitMQ 单 broker 持久卷，不宣称高可用/exactly-once；共享配额依赖 Redis AOF/noeviction/CONFIG GET，密钥轮换需同步或 UTC 日边界；无企业级额度/收费政策；无生产容量/真实退款/客户收益结论；冻结留出 3 份整份失败与历史 R4-06-04 113.8s 未达保留；S04 未重写任何历史失败/跳过记录。

## 6 部署、配置与回滚入口

- 默认：`MODEL_QUOTA_MODE=local`（无 Redis）；`RECONCILIATION_MODE=db|rabbit`；`AUDIT_ROLE=all|web|worker`；`MODEL_QUOTA_MODE=shared` 需显式 `MODEL_QUOTA_KEY_SECRET`（≥16 字符）与 Redis。
- 启动：`.\mvnw.cmd -DskipTests package` 生成 JAR；本地预览 `Start-R4Preview.ps1`（隔离 8096/55441/56796）；Compose 独立项目 `freight-audit-s02-d`（8098/55442/56797）与 `freight-audit-s03`（8090/8091/55443/56798/56380），均保留独立卷；真实凭据只放 ignored `work/` 或运行环境。
- 回滚：先停接单/消费，备份 DB+schema history、保存队列/dispatch/outbox 与 Redis quota epoch；MQ 可切 DB 模式继续持久任务（禁止 purge/删表）；配额回退必须停所有实例并显式改 `MODEL_QUOTA_MODE=local`，不自动回落；schema 不兼容恢复仅在隔离验证，正式数据不可覆盖；不自动 push/merge。详细命令见 `README.md`、`handoff/S03.md` 与 `rollback/rollback-drill.json`。

## 7 交付与简历可用事实（仅实测、合成数据）

- 可核验事实：Java 21/Spring Boot 模块化单应用；MyBatis 混合读模型与 JDBC 写事务/RLS 共存；数据库持久异步复算 + RabbitMQ Outbox/confirm/幂等消费/fencing 租约；Redis Lua 共享模型配额（默认 local、shared fail-closed）；V49 前向迁移与 V34 备份升级摘要一致；最终构建 162 tests 0F/0E/8S；普通账号 14/14 浏览器闭环；S02-D 16/16 真实多进程故障场景；S03-C 16 场景两 JVM 配额；Compose S02-D/S03 双实例与回滚；8 租户 360 混合操作 0 错误（P95 1016.7ms，复算端到端 P95 6064.7ms，取消 30/30 终态）。
- 禁止夸大：以上为本机隔离合成数据与确定性测试结果；不写生产 QPS、客户退款/收益、企业级额度、高可用、exactly-once、真实模型准确率或未经实测的容量结论；R4-06-04 ≤60s 未达继续保留。
- 证据索引：`reports/tech-upgrade/S04/20261218124837/`（`lock.json`、`summary.md`、`commands.txt`、`artifacts.sha256`、`test-results/`、`db/`、`browser/`、`faults/`、`performance/`、`security/`、`rollback/`）；历史 R4 功能矩阵与原验收保留在 `reports/r4/` 与 `docs/13-整改验收与执行台账.md` §12，未改写。
