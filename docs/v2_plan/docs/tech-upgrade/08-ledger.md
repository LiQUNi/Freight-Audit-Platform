# 技术升级执行台账（唯一状态源）

当前：用户本次明确授权完整 **S04**（最终整体验收与交付），严格按 `06-final-verification.md`；**S04 PASSED**（base HEAD `a51eb1bfb6fe0d1b5e3fccbe413d5c219a9970e5`，证据/交付提交 `33a210bdbbb8d559b9cb43bf1e4fefd14d1d6ddd`，随后纯文档提交补录本 SHA；工作卡 `handoff/S04-work-card.md`，最终报告 `handoff/S04-report.md`，交接 `handoff/S04.md`，证据目录 `reports/tech-upgrade/S04/20261218124837/`；FINAL-01～06、BASE-01～10 全部完成，S00～S04 交付完成，已停止，不自动 push/merge）。历史：S03 阶段 PASSED（S03-A `ad883fd0bd961418ced8c7fde7b6756c42023575`；S03-B NOT_NEEDED；S03-C `b51057bf95987bc09116f0fe78b95ddf3cf812d5`；S03-D 实现/部署 `6dd24249a4c1cea0a181d6575d87779d572c6cf5`、文档 `4b10d98c16b6999c5b1d1619835303df7e384f2c`；阶段交接 `handoff/S03.md`）。历史：S02-A～D 全部 PASSED（D 实现提交 `8f21e1a5093bb4ef783159ed0de5970ab0a3cea3`，S02 阶段交接 `handoff/S02.md`）；S01 全部 PASSED；最终 S02 JAR `7DA00512FB3232D16C8243888C38D02644A3FAE264AFBCE542EC47549200FFC3`（本轮 S03-A 采样即该 JAR）；历史 152 tests/0F/0E/8S、16/16 集群、Compose、14/14 浏览器、1200/十万票数据均保留。base HEAD `beb968ed3d9b750956138e0bd066278508de9d46`，`main`；用户已有 `AGENTS.md` 修改与 `v2_plan/`→`docs/v2_plan/` 计划迁移未提交，全部保留、不代为提交。下表重复的 S01-A2/B/C NOT_STARTED 为原模板遗留，实际完成依据 PASSED 行与提交。原 R4 状态仍以原 docs/13 第12节为准。

| 批次 | 状态 | Base/实现 commit | 证据索引 | 阻塞/下一步 |
|---|---|---|---|---|
| S00 | PASSED | base `8f87530`；文档 commit 见执行记录 | `reports/tech-upgrade/S00/20261217-053500/`（summary.md、test-results/baseline-verify.log、api/api-baseline.json、db/sql-baseline.log） | 完成；下一步 S01-A0 |
| S01-A0 | PASSED | base `8f87530`；实现 commit `76881ac` | `reports/tech-upgrade/S01-A0/20261217-054500/`（summary.md、dependency-tree.log、verify.log） | 完成 |
| S01-A1 | PASSED | A0 `76881ac`；实现 commit `989caf7` | `reports/tech-upgrade/S01-A1/20261217-061500/`（summary.md、verify.log、api/） | 完成 |
| S01-A2 | PASSED | A1 `989caf7`；实现 commit `312a686` | `reports/tech-upgrade/S01-A2/20261217-083000/`（summary.md、verify.log、browser/） | 完成 |
| S01-B | PASSED | A2 `312a686`；实现 commit `9affad2` | `reports/tech-upgrade/S01-B/20261217-093000/`（summary.md、verify.log、api/、browser/） | 完成 |
| S01-C | PASSED | B `9affad2`；实现 commit 见执行记录 | `reports/tech-upgrade/S01-C/20261217-102000/`（summary.md、verify.log、performance/） | 完成；S01 阶段 PASSED，停止 |
| S01-A2 | NOT_STARTED | — | — | A1 后 |
| S01-B | NOT_STARTED | — | — | A2 后 |
| S01-C | NOT_STARTED | — | — | B 后 |
| S02-A | PASSED | base `643d645`；实现 `07b99cd2303d4cded6f8aa05332cd851f8f61477` | `reports/tech-upgrade/S02-A/20261217-100610/`；`handoff/S02-A.md` | 121项0F/0E/8S；MQ-01～08通过；9组浏览器通过；本地提交完成 |
| S02-B | PASSED | base `07b99cd`；实现 `551a8dca335d5c6d0f2b82a5f94f86f7a32345b9` | `reports/tech-upgrade/S02-B/20261217-140926/`；`handoff/S02-B-report.md` | MQ-09～17通过；137项0F/0E/8S；10组浏览器；3轮DB基线；本地提交完成 |
| S02-C | PASSED | base `551a8dca335d5c6d0f2b82a5f94f86f7a32345b9`；实现 `037282882fb865ea1ac27783900a9f4ff4675273` | `reports/tech-upgrade/S02-C/20261218-025940/`；`handoff/S02-C-report.md`；`handoff/S02-A-C-handoff.md` | 本地实现提交完成；完整148+补充11分别记分母，14组浏览器；本Agent止C，D未开工 |
| S02-D | PASSED | base `8a850d3`；实现 `8f21e1a5093bb4ef783159ed0de5970ab0a3cea3` | `reports/tech-upgrade/S02-D/20261218174500/`；`handoff/S02-D-report.md`；`handoff/S02.md` | 16/16 集群、Compose、14 组浏览器、152 项全量、三轮+十万票实测完成；本地提交完成；S02 阶段 PASSED，停止不进入 S03 |
| S03-A | PASSED | base `beb968e`；交付 commit `ad883fd0bd961418ced8c7fde7b6756c42023575` | `reports/tech-upgrade/S03-A/20261218112602/`（summary.md、commands.txt、performance/s03a-sampling.json、artifacts.sha256）；`handoff/S03-A-decision.md`、`handoff/S03-A-report.md` | 缓存 NO-GO/NOT_NEEDED；共享配额 GO；下一工作卡 `handoff/S03-C-work-card.md`；本地提交完成 |
| S03-B | NOT_NEEDED | —（ADR-S03-01） | `handoff/S03-A-decision.md`；采样报告 | 实测 `storedTotals` 仅 1/29 语句、1.05% SQL 时间，远未达 ≥20% P95/≥50% 查询量门槛；不引入缓存/依赖，无试验代码 |
| S03-C | PASSED | base `ad883fd`；实现 commit `b51057bf95987bc09116f0fe78b95ddf3cf812d5` | `reports/tech-upgrade/S03-C/20261218120608/`（summary.md、commands.txt、quota/acceptance.json、test-results/verify.log、dependency-tree.txt、artifacts.sha256）；`handoff/S03-C-report.md`、`handoff/S03-C-control-marker-work-card.md` | JAR `9B0825B7…5B49`；162 tests 0F/0E/8S；16 组两 JVM 场景通过；V49 控制标记；仅共享配额替换原已保护路径，默认 local；本地提交完成 |
| S03-D | PASSED | base `9c37030`；实现/部署提交 `6dd24249a4c1cea0a181d6575d87779d572c6cf5`；文档提交 `4b10d98c16b6999c5b1d1619835303df7e384f2c` | `reports/tech-upgrade/S03-D/20261218123712/`（summary.md、commands.txt、compose/verification.json、quota-repeat/acceptance.json、test-results/verify.log、browser/summary.json、artifacts.sha256）；`handoff/S03-D-report.md`、`handoff/S03-D-work-card.md`、`handoff/S03.md` | JAR `E85CB33A…85F6`；162 tests 0F/0E/8S；16 场景两 JVM；Compose 8 项；14/14 浏览器；S03 阶段 PASSED，停止不进入 S04 |
| S04 | PASSED | base `a51eb1b`；最终 JAR `D22DA6…E3E6`；证据/交付提交 `33a210bdbbb8d559b9cb43bf1e4fefd14d1d6ddd` | `reports/tech-upgrade/S04/20261218124837/`（summary.md、commands.txt、lock.json、artifacts.sha256、test-results/、db/、browser/、faults/、performance/、security/、rollback/）；`handoff/S04-work-card.md`、`handoff/S04-report.md`、`handoff/S04.md` | 162 tests 0F/0E/8S；Fresh/V34 升级；14/14 浏览器；S02-D 16/16 集群；S03-C 16 场景；S02-D/S03 Compose；8 租户 360 混合 0 错误；安全/回滚通过；IDEA GUI BLOCKED、LIVE 未执行；S04 PASSED，最终交付完成并停止 |

## 当前工作卡（开工时从 templates/01 填入，仅一个）

### S04 · 最终整体验收与交付（PASSED）
- 批次 / 授权 / UTC：S04 / 用户本次明确授权完整 S04，按 `06-final-verification.md` / 2026-12-18T12:48:37Z。
- base HEAD / branch / dirty：`a51eb1bfb6fe0d1b5e3fccbe413d5c219a9970e5` / `main` / 用户已有 `AGENTS.md` 修改与 `v2_plan/`→`docs/v2_plan/` 迁移未提交，全部保护，不 stash/reset/暂存。
- 上一批交接与证据：S03-D PASSED（`6dd24249a4c1cea0a181d6575d87779d572c6cf5`，文档提交 `4b10d98`），阶段交接 `handoff/S03.md`，证据 `reports/tech-upgrade/S03-D/20261218123712/`；S02-D PASSED（`8f21e1a`），S01 全部 PASSED。
- 业务入口与目标：最终构建离线回归、Fresh DB 全迁移与 V34 备份升级、JVM/Compose 部署、14 组普通账号浏览器主流程、S02 多进程故障集群、S03 两 JVM 共享配额与 Redis 故障、混合并发/性能、可观测性与安全审计、隔离备份/回滚演练；不新增技术栈或业务功能。
- 允许改动：新增 S04 验收/迁移/并发/回滚脚本（`scripts/`）、S04 报告/台账/阶段交接/最终交付文档；仅为实际失败的必要最小修复才改部署配置/测试；不改业务规则、金额、权限、RLS、状态机，不编辑 V1～V49。
- 禁止：用户 8086/8087 及其数据库、真实外部模型/真实退款/外发、删除失败/跳过记录、伪造 LIVE/IDEA/生产/客户收益、自动 push/merge/amend、破坏性清理隔离卷。
- 隔离环境：PG `audit-r4-preview-pg`（`r4-isolated`，55441）；RabbitMQ `freight-audit-s02-mq-rabbitmq-1`（`s02-isolated`，56796）；Redis `freight-audit-s03c-redis`（`s03-isolated`，56379）；Compose 独立项目 `freight-audit-s02-d`（8098/55442/56797）与 `freight-audit-s03`（8090/8091/55443/56798/56380）；验收 JVM 8096/8097；凭据只读 ignored `work/`。
- 测试 ID / 断言：FINAL-01～FINAL-06、BASE-01～BASE-10；回归 MQ-01～MQ-29、RD-10～RD-19、MB-01～MB-22 关键断言；14 组浏览器；混合并发至少 3 轮；全量离线 verify。
- 退出门禁：最终 verify 0F/0E（保留原跳过说明）；Fresh/V34 升级 schema/RLS/FK/历史摘要/角色分离；14 组浏览器 exit 0；S02-D 16 场景与 S03 两 JVM 16 场景通过；S02-D/S03 Compose 通过；混合并发 3 轮原始样本；可观测性/安全/回滚证据；台账、最终报告、阶段交接、提交 `docs(upgrade): finalize verified delivery evidence`；完成后停止，不自动 push/merge。
- 证据目录：`reports/tech-upgrade/S04/20261218124837/`（已完成归档：summary.md、commands.txt、lock.json、artifacts.sha256、test-results/、db/、browser/、faults/、performance/、security/、rollback/）。
- 实际结果（2026-12-18T14:00Z）：最终 JAR `D22DA63BE816026823EE00DCAA676171DE5D9D93D642FB02B57DA5DB0EDCE3E6`；`mvnw clean verify` 162 tests/0F/0E/8S BUILD SUCCESS；Fresh V49 49 迁移/RLS 50 表 56 策略/62 复合 FK/runtime 跨租户 0 行与 DDL 拒绝；V34 合成备份升级 53 表摘要一致、5 新表 0 行；14/14 普通账号浏览器 exit 0；S02-D 16/16 集群 888.3s；S03-C 两 JVM 16 场景 131s；S02-D Compose 82.9s、S03 Compose 92.9s；8 租户/8 并发/3 轮/360 混合操作 0 错误（总体 P50/P95/P99 49.5/1016.7/5659.6ms，复算端到端 P95 6064.7ms，取消 30/30 CANCELLED）；可观测性 18 指标族/配额计数 0→1/标签无高基数 PII/25 密钥 0 泄漏/源文件未改；回滚 DB dump SHA `D7C028…9D44F2` 恢复一致、MQ 队列 ready=1 保留且 DB 模式完成、Redis fail-closed/AOF/显式 local、S01-C 旧 JAR 隔离 V34 与 V49 探测通过；卷保留。报告 `handoff/S04-report.md`、交接 `handoff/S04.md`。
- 未验/阻塞：IDEA GUI 无桌面自动化，按规格 BLOCKED；LIVE 模型无密钥/授权未执行；缓存分支 NOT_NEEDED（N/A）。
- 提交：已显式暂存并本地提交 `33a210bdbbb8d559b9cb43bf1e4fefd14d1d6ddd`（`docs(upgrade): finalize verified delivery evidence`，14 文件，含 4 个新 S04 验收脚本、4 个隔离白名单扩展、S04 报告/交接/工作卡、台账、HANDOFF 与 05 入口）；用户既有 `AGENTS.md` 与 `v2_plan/`→`docs/v2_plan/` 迁移仍未暂存、未提交。随后以纯文档提交补录本 SHA；S00～S04 最终交付完成，已停止，不自动 push/merge，后续变更需另行授权。

### S03-D · S03 收口、部署与阶段交接（PASSED）
- 批次 / 授权 / UTC：S03-D / 用户本次明确授权完整 S03，按 `05-redis.md` §6 / 2026-12-18T12:10Z。
- base HEAD / branch / dirty：`b51057bf95987bc09116f0fe78b95ddf3cf812d5` / `main` / 用户已有 `AGENTS.md` 与 `docs/v2_plan` 其他迁移未提交，全部保护不暂存。
- 上一批交接与证据：S03-A PASSED（缓存 NOT_NEEDED）；S03-C PASSED（共享配额实现，162 tests 0F/0E/8S，16 组两 JVM 验收，`reports/tech-upgrade/S03-C/20261218120608/`）。
- 业务入口与当前行为：默认 `MODEL_QUOTA_MODE=local` 保持原 DemoQuota；`shared` 使用 Redis `freight:{modelquota}` Lua + PG `audit_quota_day` 控制标记，fail-closed；无缓存分支/依赖；无企业额度；未改业务状态机/金额/权限/RLS/MQ。
- 允许改动：新增 `compose.s03.yml`、`scripts/verify-s03-compose.mjs`、S03-D 浏览器运行脚本/隔离 harness 允许 S03-D 任务名、README/.env.example S03 配置/运维/备份恢复/回退/限制、阶段交接 `handoff/S03-D-report.md` 与 `handoff/S03.md`、台账；仅测试脚本/文档/部署配置，业务源码不改（除非发现范围内缺陷）。实际白名单内缺陷修复：`SharedModelQuota.readiness()` 在 Redis 故障后仍返回缓存 ready → 改为每次健康检查执行 `checkReady()`；`scripts/reconciliation-wait.mjs` 修复 Playwright 异步谓词未等待 Promise 的测试缺陷（`page.evaluate` 轮询），不改变业务断言。
- 禁止：改 V1～V49、改业务规则/金额/权限/RLS/状态机/未授权产品决策、自动 push/merge/amend、用户 8086/8087、真实外部模型、FLUSHALL、删除隔离数据卷。
- 环境：隔离 PG `audit-r4-preview-pg`（r4-isolated 55441）；隔离 Redis `freight-audit-s03c-redis`（s03-isolated 56379）；隔离 RabbitMQ `freight-audit-s02-mq-rabbitmq-1`（s02-isolated 56796）；预览 8096；Compose 独立项目 `freight-audit-s03`（DB 55443/Rabbit 56798/Redis 56380/web 8090/web2 8091）；fake gateway 18080；所有凭据只在 ignored work/。
- 测试 ID / 断言：RD-19（收口/两 flag 独立/清理/报告/重复运行）、S03-D Compose 启动/故障/回退/备份恢复演练、BASE-03/普通账号浏览器相关流程（14 组沿用 S02-D 套件在最终 JAR 上回归）、无密钥离线回归、全量 verify 复用同源码证据；证据 `reports/tech-upgrade/S03-D/<ts>/`。
- 退出门禁 / 预期 commit：Compose 验证（两 web 容器共享计数、Redis 故障 fail-closed、重启保留、显式 local 回退、卷保留）、浏览器 14/14（或记录失败项与原因）、README/运维/限制完整、阶段交接 `handoff/S03.md`、台账 PASSED 与真实 SHA；commit `docs(redis): close measured resource governance acceptance`；完成后停止，不进入 S04。
- 实际结果（2026-12-18T12:37Z）：新增 `compose.s03.yml`（隔离项目 `freight-audit-s03`，postgres/rabbitmq/redis/migrate/web/web2/worker，独立卷）与 `scripts/verify-s03-compose.mjs`；修复 `SharedModelQuota.readiness()` 缓存 ready 缺陷（发现于 Compose 停 Redis 后 `/health` 仍 ready；改为每次检查，不串行）；修复 `scripts/reconciliation-wait.mjs` 异步谓词等待缺陷（Playwright `waitForFunction(async...)` 不等待 Promise，导致调整流程提前导入 409；改 `page.evaluate` 轮询）；隔离脚本增加 `S03-D` 任务白名单；README/.env.example 增 S03 配置/Compose/故障/回退/备份恢复/限制。最终 JAR `E85CB33A6E92E3ACDCF8CD5FA1108EB53DCF6190FAD3194D714C03FBBD9685F6`；全量 verify 162 tests/0F/0E/8S BUILD SUCCESS；最终 JAR 两 JVM 16 场景 exit 0（global 150/160 并发、IP 20+XFF、冷却、模型失败仍计数、超时/Redis down/策略/AOF/内存 fail-closed、AOF 重启保留、DEL 数据丢失阻断、PDF fallback、指标/日志隐私、local/缺密钥/非法模式）；Compose 8 项检查全部 true（两容器共享 total 1→2、停 Redis degraded/400、启动后 2→3、显式 local 回退 503 且 total 仍 3、三卷保留）；最终 JAR 普通账号浏览器 14/14 exit 0（预览 8096/隔离 PG 55441/隔离 Rabbit 56796/`audit_r4_preview`/无模型密钥；调试期 2 组白名单拒绝、调整 409 与预览后台会话过期均记录且最终通过）。证据 `reports/tech-upgrade/S03-D/20261218123712/`（summary.md、commands.txt、compose/verification.json、quota-repeat/acceptance.json、test-results/verify.log+surefire、browser/summary.json 及 14 组、artifacts.sha256）；报告 `handoff/S03-D-report.md`、工作卡 `handoff/S03-D-work-card.md`、阶段交接 `handoff/S03.md`。
- 下一动作：已完成本地提交并停止；S03 阶段 PASSED，不进入 S04（S04 需用户另行授权）。

### S03-C · 多实例共享模型配额（PASSED）
- 批次 / 授权 / UTC：S03-C / 用户本次明确授权完整 S03，按 `05-redis.md` 与 S03-A ADR（共享配额 GO）/ 2026-12-18T11:30Z 开工。
- base HEAD / branch / dirty：`ad883fd0bd961418ced8c7fde7b6756c42023575` / `main` / 用户已有 `AGENTS.md` 与 `docs/v2_plan` 其它迁移未提交，全部保护，不 stash/reset/暂存。
- 上一批交接与证据：S03-A PASSED（`handoff/S03-A-decision.md`、`handoff/S03-A-report.md`、`reports/tech-upgrade/S03-A/20261218112602/`）；S03-B NOT_NEEDED（ADR）。
- 业务入口：`DemoQuota.acquire(session,ip)` 调用点 `AuditApplicationService.compatibleDispute/extract/extractForm/generate`（lines 158/184/201/234）与 `ContractExtractionApplicationService.candidate`（line 60，经 `extract`/`extractFile`）；`ModelGateway.generate` 仍只在这些受保护路径之后调用。
- 当前真实行为及源码定位：`security/DemoQuota.java` 单 JVM `synchronized` 内存计数（UTC 150/session 5/IP 20/冷却 5s）；多实例实测两 JVM 各 20 允许（40 次 fake model 调用），IP 上限 20 被突破 2 倍；Redis 尚未引入。
- 目标行为与兼容合同：保留原 `acquire(session,ip)` 语义与错误文案；新增 `audit.quota.mode=local|shared` 默认 `local`（原 DemoQuota，旧测试继续通过）；`shared` 使用真实 Redis Lua 一次原子完成全部检查+计数+冷却，Redis TIME 计算 UTC 日/毫秒，统一 hash tag，返回 ALLOWED/GLOBAL_LIMIT/SESSION_LIMIT/IP_LIMIT/COOLDOWN/UNAVAILABLE/RETRY_DAY；拒绝不扣计数，已批准上游失败仍计数不退还；共享模式 Redis down/超时/写拒绝/数据丢失 fail-closed，不静默回退每实例 local，结果未知不盲重试不重复扣、不发模型请求；key 用受控摘要不记录原 IP/session/token，日志只原因码，指标低基数无 IP/session/tenant 标签；Redis 隔离实例 noeviction/AOF/内存上限/密码/独立 volume；最小 PG 控制标记（下一未用 V49）检测当日数据丢失并阻断至 UTC 换日或可信恢复；不新增企业额度/收费政策，不改模型超时/脱敏/人工录入/未受保护路径。
- 允许改动：`pom.xml`（Boot 4.1.3 兼容 Spring Data Redis/Lettuce 最小依赖）；`application.properties`（quota 配置默认 local，无凭据）；`security/DemoQuota.java` 或新增 `security/ModelQuota*`/Lua 资源/调用点最小适配；`RuntimeDatabaseProvisioner` 与 V49 控制标记表；必要健康/启动 readiness 检查；隔离 Redis Compose/脚本/README/配置样例；新增共享配额真实 Redis 测试；台账/报告/交接。
- 禁止：改金额/规则/状态机/权限/RLS/审计/500 票检查点/发布指针/MQ；改 V1～V48；Redisson/分布式锁/会话迁移/企业收费额度/缓存所有 GET/向量库；改 ModelGateway 外部协议或超时；用户 8086/8087 与数据库；真实外部模型；push/merge/amend；INV-01～14 全部适用。
- 依赖/迁移/配置/安全风险：Spring Data Redis 版本由 Boot 4.1.3 BOM 解析并记录依赖树；V49 仅最小全局控制标记表/授权，兼容历史/新库，不改业务表；Redis 密码只在 ignored `work/` 与运行环境，不进 Git/日志；默认 local 不影响原启动/无密钥离线。
- 隔离环境：隔离 PG `audit-r4-preview-pg`（r4-isolated，127.0.0.1:55441，runtime `audit_r4_preview_runtime`）；新增隔离 Redis 容器（label `s03-isolated`，127.0.0.1 专用端口/volume，noeviction/AOF/密码）；应用验收 8099/8100；禁止 8086/8087。
- 测试 ID / 断言：RD-10～RD-18、BASE-01～10 与旧 `SecurityBoundaryTest.quotaHasCooldownSessionIpGlobalAndUtcReset`、无密钥离线回归；两独立 JVM 并发 151+（全局恰 150，fake model 调用数相等）、session 5/IP 20/冷却 4999/5000ms/同 session 并发最多 1、UTC 日切/TTL/时钟偏差、模型失败仍计数、超时拒绝不发调用、down/写拒绝 fail-closed、重启 AOF 不丢/数据丢失阻断、原 PDF fallback/文本/人工/无 key、IP/session 欺骗与 key/log/metrics 隐私、local/shared 切换安全。
- 退出门禁 / 预期 commit：RD-10～18 + BASE + 全量离线 + 真实两进程/Redis 故障与恢复证据；报告/台账/交接；commit `feat(redis): enforce shared model call quotas`；失败撤回共享保持 local，不空提交。
- 实际结果（2026-12-18T12:06Z）：`pom.xml` 增 Boot 4.1.3 BOM 的 `spring-boot-starter-data-redis`（spring-data-redis 4.1.3/lettuce 7.5.2）；新增 `SharedQuotaStore`、`SharedModelQuota`、`redis/quota-core.lua`、V49 `audit_quota_day`（独立工作卡已建）、`SharedModelQuotaIntegrationTest`（9 用例）；`DemoQuota` 默认 local 保留原算法/文案，shared 委托并统一异常/低基数指标；`/health` 增 `quota/quota_mode`；`application.properties` 增 `audit.quota.mode` 默认 local、`audit.quota.key-secret`、Redis 200ms 超时、无真实凭据。更新 `MixedPersistencePerformanceTest` 两条与 S03 授权冲突的类不存在断言为 S01 读仓库不引用 Redis/Lettuce（保留 MyBatis 无缓存等断言，依据 ADR-S03-01）。全量 verify：162 tests/0F/0E/8S BUILD SUCCESS（日志 `reports/tech-upgrade/S03-C/20261218120608/test-results/verify.log`）。两 JVM 真实 Redis 验收 exit 0（16 场景：global 150/160 并发、IP 20+伪造 XFF、冷却 5.15s、模型失败仍计数、CLIENT PAUSE 超时 0 fake、Redis down/策略/AOF/内存拒绝 fail-closed、AOF 重启 total 保留、DEL 数据丢失阻断、PDF 原件 fallback、指标/日志隐私、local 模式无 Redis、缺密钥/非法模式）。JAR `9B0825B74A3352E05ED0D796ADBC17FDA9DC716D813B190EAB14E00FA64B5B49`。证据 `reports/tech-upgrade/S03-C/20261218120608/`（summary.md、commands.txt、quota/acceptance.json、dependency-tree.txt、artifacts.sha256）；报告 `handoff/S03-C-report.md`。
- 下一动作：显式暂存 S03-C 源码/测试/脚本/文档并本地提交 `feat(redis): enforce shared model call quotas`，随后纯文档补录 SHA/PASSED 并开 S03-D。

### S03-A · 需求与收益门禁（PASSED）
- 批次 / 授权 / UTC：S03-A / 用户本次明确授权完整 S03，按 `05-redis.md` 先做 A 决策 / 2026-12-18T11:23Z～11:26Z。
- base HEAD / branch / dirty：`beb968ed3d9b750956138e0bd066278508de9d46` / `main` / 用户已有 `AGENTS.md` 与 `docs/v2_plan` 迁移未提交，全部保护，不 stash/reset/暂存。
- 上一批交接与证据：`handoff/S02.md`、`handoff/S02-D-report.md`、`reports/tech-upgrade/S02-D/20261218174500/`；S02 全部 PASSED，同源 JAR `7DA00512…FFC3` 可复用。
- 业务入口：`ParcelRelationImportService.detail` → `ParcelRelationRepository.storedTotals/totals/usedContracts`；`DemoQuota.acquire` 全部调用者与 `ModelGateway.generate` 全部调用者；V23 触发器与 `audit_run.statistics` 写者。
- 当前真实行为及源码定位：`storedTotals` 单条唯一索引查询读取约 614～686B statistics；detail 每请求约 29 条 SQL，含动态调整/重复复核/评估/发现/未匹配/合同/分页；`statistics` 写者仅 `completeRun`（relation run）与 `AuditBatch`（legacy dataset）；V23 只保护状态/检查点/token，不保护 statistics（runtime 可 UPDATE，实测成功并回滚）；`DemoQuota` 为单 JVM 内存计数。
- 目标行为与兼容合同：仅采样与决策，无业务实现；缓存仅允许不可变已发布 statistics，门槛 P95 降 ≥20% 或查询量降 ≥50%，否则 NOT_NEEDED；共享配额默认只替换已保护路径计数并保持 UTC 150/5/20/冷却 5s，不新增企业额度。
- 允许改动：采样脚本 `scripts/sample-s03a-resources.mjs`、ADR/报告/下一工作卡、台账；无生产源码/迁移/依赖变更。
- 禁止：业务实现、Redis 安装/缓存试验（门槛已不成立）、改 V1～V48、改金额/规则/权限/RLS/MQ、用户 8086/8087、LIVE 模型、push/merge/amend。
- 隔离环境：`audit-r4-preview-pg`（r4-isolated，127.0.0.1:55441，runtime 非 owner/super/bypass）；真实 JVM 8099/8100；本地 fake gateway 18080；采样期间临时 `ALTER ROLE … SET log_min_duration_statement=0` 已 RESET；合成租户密码哈希临时替换已恢复。
- 测试 ID / 断言：RD-00（SQL 采样与两 JVM 配额基线）：真实 1200/100k 三租户、固定分布 3 轮×60、PG 日志语句数/时长、EXPLAIN、Hikari/CPU、statistics 不可变证据、两 JVM 21 会话配额反例 + fake model 实际调用计数；未 GO 不执行 RD-01～09。
- 退出门禁 / 预期 commit：ADR、采样报告、两项 GO/NO-GO、下一工作卡；commit `docs(redis): record cache and shared quota feasibility`。
- 实际结果：`reports/tech-upgrade/S03-A/20261218112602/performance/s03a-sampling.json`；detail P95 73.85/65.70/61.29 ms，0 错误，29.00～29.02 语句/请求，storedTotals 1 条/请求、0.238 ms、1.05% SQL 时间；fallback 16.273/1098.705 ms；两 JVM 各 20 允许+1 拒绝、fake model 40 次（IP 上限 20 被突破 2 倍）。决策：缓存 NO-GO/NOT_NEEDED，共享配额 GO；下一动作本地提交 S03-A 文档，补录 SHA/PASSED，开 S03-C。

### S02-D · 部署、多实例与验证（PASSED）
- 批次 / 授权：S02-D / 用户本次明确授权 S02-D（完整 S02 最后批次）；A/B/C 已 PASSED（C 实现提交 `037282882fb865ea1ac27783900a9f4ff4675273`），不重做、不进入 S03/Redis。
- base HEAD / branch / dirty：`8a850d39e608395aa1ac79bd7e5d476d8cb2bfa4` / `main` / 用户已有 `AGENTS.md` 修改与 `docs/v2_plan` 计划迁移未提交，全部保护，不 stash/reset/暂存。
- 上一批交接与证据：`handoff/S02-A-C-handoff.md`、`handoff/S02-C-report.md`、`reports/tech-upgrade/S02-C/20261218-025940/`；C 最终完整 148 项 0F/0E/8S、同源 Rabbit 11 项、14 组浏览器；JAR `59D51C39…B2E591`，V45 冻结。
- 业务入口：同一 JAR 角色 `audit.role=all|web|worker`（默认 all 保持旧行为）；web=HTTP+原文档任务+可选 outbox publisher；worker=复算 consumer/DB 执行+必要恢复，关闭文档任务恢复/调度、AuditBatch 启动恢复/定时、seed、模型与业务 HTTP。`ReconciliationRabbitTransport`/`Configuration`、`ReconciliationDispatchWorker`、`ReconciliationOutboxRepository`、`ReconciliationRecovery`、`AuditBatch`、`DocumentTaskWorker`、`SecurityConfiguration`、`AuditApplicationService.health`、`ParcelRelationImportService`。
- 当前真实行为及源码定位：C 为单完整 web 进程承载 consumer/publisher/文档任务/seed/恢复；`/health` 仅返回固定 healthy，无 DB/调度区分；无低基数调度指标；无生产默认关闭的 failpoint；无 web/worker 双角色部署与回退演练；性能仅 B 的 DB 1200 票基线，无原同步/Rabbit 对照与十万票实测。
- 目标行为与兼容合同：角色隔离不改变任何金额/状态机/权限/RLS/500 票检查点/发布指针/HTTP 契约；`/health` DB 不可用返回 503 且明确 database=down，调度 degraded（broker 不可用等）保持 HTTP 200 且 scheduling=degraded，避免 broker 恢复前 web 不可访问；低基数指标 `dispatch/publish/confirm/return/retry/dead`、queue depth/age、run/chunk duration、lease lost，active per tenant 仅日志诊断；日志只带 run/event ID，不含消息正文/凭据；failpoint 默认关闭（`audit.failpoint` 空），仅用于真实 kill/暂停/超时/取消竞争等验证。
- 允许改动：`src/main/resources/application.properties`；`FreightAuditApplication`；`ingestion/Reconciliation{RabbitConfiguration,RabbitTransport,DispatchWorker}`、`reconciliation/Reconciliation{OutboxRepository,DispatchRepository,Recovery,Message}` 必要指标/健康/角色/超时配置；`ingestion/ParcelRelationImportService`（仅 failpoint/指标/租约可配置/无业务规则变化）；`batch/AuditBatch`、`contract/DocumentTaskWorker`、`security/SecurityConfiguration`、`ingestion/AuditApplicationService`（角色与健康）；新增最小 `ReconciliationMetrics`/`ReconciliationSchedulingState`/`AuditFailpoint`；部署 `compose.s02-d.yml`、启动/停止脚本；测试与验收/压测脚本；台账、报告、交接文档。不改 V1–V45，不改 MyBatis 读模型与写 SQL 业务语义。
- 禁止：S03/Redis、改写已发布迁移、金额/规则/状态机/权限/RLS 降级、用户 8086/8087 与其数据库、破坏性清理 volume、push/merge/amend、未授权 LIVE 模型调用、用 202 冒充复算加速。
- 依赖/迁移/配置/安全风险：原计划不新增迁移，但实测暴露两项必要最小前向迁移（不改 V1–V45）：`V46__reconciliation_metrics.sql`（runtime 可执行的低基数聚合函数，避免暴露租户行）、`V47__dispatch_claim_horizon.sql` 与 `V48__dispatch_claim_horizon_tenant.sql`（租户级 dispatch claim horizon 对齐函数；V47 已应用后经真实集群反例发现 owner 身份不同，按前向迁移原则以 V48 create or replace 修正，不改写 V47）；新配置项默认值保持原行为；worker 角色已在真实部署/Compose/测试中验证不启动文档任务恢复/定时、seed、模型和 HTTP；真实 broker/DB 故障注入仅限 `r4-isolated`/`s02-isolated` 资源。
- 隔离环境：`audit-r4-preview-pg`（127.0.0.1:55441/audit_r4_preview，label r4-isolated，runtime 角色非 owner/non-superuser/NOBYPASSRLS）、`freight-audit-s02-mq-rabbitmq-1`（127.0.0.1:56796，label s02-isolated，持久卷 `freight-audit-s02-mq_s02-rabbit-data`）、预览应用 8096（验收前核对 JAR/主源一致）；新增 Compose 使用独立 project/volume/端口；凭据仅从 ignored `work/` 读取，不打印不入库。
- 测试 ID / 断言：MQ-20（confirm 后 SENT 前 kill 同 event 重投只完成一次）、MQ-21（完成事务后 ACK 前 kill/重复消息 no-op）、MQ-23（两 worker 同 run/长 chunk 唯一执行权）、MQ-24（1200 票第 2 块前后 kill、broker/DB 暂停恢复断点续算无漏重）、MQ-26（broker 持久卷重启/消费超时恢复）、MQ-27（db/rabbit 切换与 worker-only 同源无双执行/回退对账）、MQ-28（原同步/DB/Rabbit 三轮同数据与十万票原规模，分报 submit/排队/计算/端到端）、MQ-29（普通账号全流程、状态/告警/权限/源事实/无 Redis）；回归 MQ-01～19、BASE-01～10、14 组浏览器。
- 退出门禁 / 预期 commit：全部强制断言、故障前后 DB/行数/token/offset/发布指针/摘要/审计/告警/重投记录、性能原始样本、报告与交接、diff/秘密/显式暂存检查；commit `test(mq): verify redelivery leases and workload isolation`。
- 白名单必要补充（已完成并记录）：新增 `security/AuditRole`、`security/AuditFailpoint`、`reconciliation/ReconciliationSchedulingState`、`reconciliation/ReconciliationMetrics`、`reconciliation/ReconciliationMetricsPoller`、V46/V47/V48；修改 `AuditController`/`AuditApplicationService`/`TenantDataSource`（health 503/200 与超时）、`AuditBatch`（dailyTask 保持 4 参反射兼容并字段注入角色）、`DocumentTaskWorker`/`SecurityConfiguration`/`ModelGateway`（角色隔离）、`ReconciliationRabbitConfiguration`/`RabbitTransport`/`DispatchWorker`/`OutboxRepository`/`DispatchRepository`（consumer/publisher 角色、超时、指标、fencing 语义）、`ParcelRelationImportService`（failpoint/指标/可配置租约/ExecutionLostException）、`ParcelRelationRepository`（claim horizon 函数调用）、`RuntimeDatabaseProvisioner`（V46/V48 函数授权）；新增 `ReconciliationRoleAndHealthTest`；新增 `compose.s02-d.yml`、`scripts/{Start-S02D.ps1,Stop-S02D.ps1,s02d-harness.mjs,accept-s02d-cluster.mjs,benchmark-s02d.mjs,verify-s02d-compose.mjs}`、README 与 `.run` Web/Worker 配置；白名单验收脚本增加 S02-D。测试首次失败（1F/25E：runtime 直接写 dispatch 无授权、dailyTask 反射签名）已通过 V47/V48 与字段注入修复，未改正确预期。
- 实际验收证据（`reports/tech-upgrade/S02-D/20261218174500/`）：`test-results/verify.log`（最终 152 tests/0F/0E/8S，exit 0；首次失败日志保留）、`cluster/summary.json` 与 16 场景 result/日志（16/16 PASS，exit 0；lease-expiry 首跑暴露真实 fencing 缺陷已修，broker-restart 首跑测试就绪判断修复历史保留）、`compose/verification.json`（migrate 先行/runtime role/broker 断开查询 200 degraded/broker 恢复完成）、`browser/summary.json`（14/14 exit 0，最终 JAR）、`performance/benchmark.json`（1200 三轮 submit P95 降幅 DB 64.93%/Rabbit 69.04%，execution P95 -13.53%/-0.12%；十万票执行 137.8/169.1/171.5s，历史 ≤60s 未达保留）、`db/environment.json`、`summary.md`、`commands.txt`、`artifacts.sha256`。当前无未满足的 D 强制验收；IDEA GUI 未点击、LIVE 未执行、单 broker 无 HA 如实限制。

### S02-A · 执行权与输入一致性（IN_PROGRESS；保留首次核查历史）
- 10:13 UTC 最终源码全量：`verify-final-v37-recovery.log` 退出0，121项0F/0E/8S，7:31；原容量/性能/holdout/LIVE门控跳过逐项在 `20261217-100610/test-results/summary.json`，不计PASS。JAR AC85DA935F23ED1CD11A8509D895A9DC473F21EE2AA4385CC95A164E1F521C35，生产源码清单hash 924C3C315522D26C36E4EAB93DB7D2D3EB43C9624DBCF5F3B964F148F5260398。隔离8096/55441真实35→37升级通过，runtime非owner/non-superuser/NOBYPASSRLS，无资源锁表直接INSERT，函数jit=off/UTC。最终构建下互斥、关系、调整（原20秒门槛）、合同、案件、安全、账单表、图片候选8组浏览器已通过，正式证据统一复制至该目录browser；真实重启恢复浏览器进行中。未达到最后门禁前仍IN_PROGRESS，不进入B，不提交。
- 最新核查补充：V37 将 manifest 函数序列化时区固定 UTC，真实 UTC/Los_Angeles 反例先失败后通过；implementation 升至 chunked-3，旧实验 checkpoint 不静默兼容。`verify-final-v36-auth.log` 实际119项0F/0E/8S，但尚无 V37 最终全验。MQ-04 调用链继续发现 `AuditBatch.recoverOrphans` 的旧 Spring Batch 启动扫描无条件标记 RUNNING 为 FAILED，会抢占 relation 有效租约。当前白名单增加该方法的最小 relation 排除条件及 `ApplicationFlowTest` 真实入口反例，保留原 Spring Batch 恢复测试；修复前不得启动 B 或完成提交。
- 接续：用户明确回复“批准该保守互斥策略，继续实施 S02”，04-mq §3.2 决策门已解除；Docker 29.8.2 可用，初始无容器。2026-12-17 接续状态 IN_PROGRESS，标题中的 BLOCKED 仅对应首次核查历史。
- 当前最小变更白名单：`ParcelRelationRepository.startRun/claim/lockRun/commitChunk/cancelConfirmed/failRun/completeRun/recoverRuns`，`ParcelRelationImportService.prepareRun/executeRun/resume/rateChunk`，`ReconciliationRecovery.ready`；`ReconciliationRunTest` 调用参数适配及新增 `ReconciliationOwnershipTest` 真实 PG 反例。先修执行权；输入闭包及 manifest 在同一 A 内后续完成，不以该子集宣称批次通过。必要后续白名单须先补充记录。
- 输入一致性白名单补充：新增下一迁移 V35（实际最高 V34），仅持久化 run 输入清单/请求身份及资源保护函数与源事实触发器；`ParcelRelationRepository` 清单冻结/校验调用，`ParcelRelationImportService.confirm/prepareRun/executeRun/resume`、`BillCandidateImportService.confirm` 的冻结时点；`ErrorAdvice` 仅识别专用源事实冲突 SQLSTATE 并返回 409；真实 PG 依赖/并发/回滚/迁移测试。必要性：MQ-06/MQ-08，读取跨输入最新收费和待关联调整的动态账单号/行号，现有摘要不覆盖；不能仅锁当前 input 或仅给调整接口补判断。DB 统一写入保护覆盖 CSV/XLSX、账单候选、调整/重复复核、合同发布/撤回，不改计价或文档任务状态机。`TenantTransactions.recovery` 仅用于原系统恢复的状态/审计原子提交，保留同一事务管理器；无新 DataSource。
- 接续白名单补充（同一 A，不新增批次）：`TenantAccess.requireReconciliation` 按原动作角色重验；`RuntimeDatabaseProvisioner` 仅为资源锁函数加 EXECUTE，资源元数据表不授予运行角色直接 DML；`TenantTransactions.execution` 为单块/发布事务设置 Spring/PG 时限。新增 `security/ReconciliationMigrationTest` 真实 V34 数据升级及十万资源键、非 owner/RLS/函数权限反例；`ReconciliationRecoveryProbe` 在两个独立 JVM 运行真实恢复，禁止启动第二完整文档实例；原 `ReconciliationRunTest.Scope` 关闭其 runtime pool（此前重复测试出现过期连接告警），用于向隔离子进程传入测试凭据，不输出或入库密码；`scripts/accept-r4-run-recovery.mjs` 的故障样本复制 input_manifest/request 字段，原金额、检查点、恢复、取消、越权断言不删。
- 已执行中间证据（不是批次通过）：`ownership-red.log` 三项真实失败；`ownership-expanded.log` 14 项 0F/0E/1S；`verify-execution.log` 107 项 0F/0E/8S（仅执行权子集源码，不能替代最终回归）；`manifest-reference-auth.log` 16 项 0F/0E/0S；`manifest-migration-http-retest.log` 18 项 0F/0E/0S，含 V34→V35、100000 个元数据资源行锁、运行角色无锁表直接写授权及跨租户锁拒绝。首次 migration/http 测试编译失败（测试包无法访问包内 Bean 工厂），仅将测试移至 security 包后复测通过，未放宽生产可见性。所有路径前缀 `reports/tech-upgrade/S02-A/resume/test-results/`。
- 当前风险：真实输入清单/触发器增加了 1200 票测试耗时，性能对照尚未完成，不能宣称无退化；大数据完整业务负载未测。资源锁初版 advisory 方案已在未发布 V35 中改为元数据 tuple lock，避免十万资源键耗尽 shared locks；PG 强制租户策略保留，锁函数限定当前租户，SQLSTATE P0206 为明确 409，不捕获其它数据库异常伪造成功。最终 MQ-01～08 映射、全量回归、普通账号浏览器、Git 门禁仍待完成。
- 真实最终前置回归：`verify-final.log` 119 项 0F/0E/8S，JAR `B4ED09D38393B6A131251DB8D95A97CC8B1298C8B6BE1FC72E7DB8C324D37146`，生产源码清单 hash `CB8BB7C2117DBDA59724C0192C6F7F5A7B5737940BA9B801EB6AD19116BFAB72`；`reports/tech-upgrade/S02-A/20261217-090401/`。真实 8096/55441 隔离普通账号：源互斥 UI、关系、案件、合同、安全通过；调整脚本 line95 超时，不能计 PASS。数据库显示同一动作三个复算约 22 秒完成，未篡改测试等待或金额。
- 白名单必要修复：MQ-06 相关普通账号调整流程超时 → duplicate review→三个同步 executeRun→输入清单捕获/执行前/发布前查询 → 真实 `EXPLAIN ANALYZE` 同一输入 manifest 默认 JIT 3244.216ms，session JIT off 91.561ms（诊断单样本，不是阶段性能结论），证据 `20261217-090401/performance/manifest-{default,jit-off}.log`。只增加实际下一未用 V36，函数局部 `jit=off`，不改任何金额公式、SQL 结果、校验或全局 PG 设置；V35 已在该隔离实例应用，不 repair/改写其 checksum。完成新构建/迁移/回归/调整 UI 复验前仍为 IN_PROGRESS。浏览器证据辅助支持 S02-A 的变更仅限 scripts/{isolated,r4-isolated}.mjs 复用原隔离核验与新 accept-s02-input-guard.mjs；未放宽原端口、角色、JAR、容器归属检查。
- MQ-05 提交边界补充：复查发现旧中途撤权用例在注入点主动调用权限检查，不能证明生产提交边界；移除测试内检查，仅真实撤权后，`revocation-real-boundary-red.log` 实际 FAIL（预期当块0条，实际2条）。仅在生产 `executeRun` 的 rateChunk 后/commitChunk 前及最终 totals 后/completeRun 前增加权限重验；相同用例 `revocation-real-boundary-green.log` 1项0F/0E/0S。此前 V36 整体验证虽119项0F/0E/8S，仍不能作为修复后最终版本；当前正在执行 `verify-final-v36-auth.log`，未完成前不提交、不进 B。没有删除断言或改变正确预期。
- 文档入口白名单补充：根 HANDOFF.md 与 docs/05 仅增加指向用户指定 docs/v2_plan 的启动/台账/交接索引，保留 R4 历史正文，不维护第二份实时状态；不修改用户原 AGENTS 或替用户提交其它计划迁移文件。
- 原有基线真实执行：`.\mvnw.cmd -B test '-Dtest=ReconciliationRunTest' '-Daudit.testcontainers=true'`，6 tests / 0 failures / 0 errors / 1 skipped（原门控项），报告 `reports/tech-upgrade/S02-A/resume/test-results/baseline.log`；第一次未正确引用 PowerShell -D 参数导致 lifecycle 解析失败，已修正命令，未改测试。
- 授权：本次用户明确授权 S02 全阶段，按 A→B→C→D；无后续阶段授权。核查 UTC：2026-12-17T07:54:30Z。
- base/branch：`643d6451bc1e02b65caaae53739d4a01c3f18533` / `main`；用户改动见本页当前说明，不 stash/reset/移动/提交。
- 上一批：S01-C 提交存在，summary.md、verify.log、performance/perf-run.log 存在；现有两个 target JAR SHA256 均为 `E948448945248D4319E111BAF71FC780563DBB330B08E048D6251392E9EBFB4B`。属于历史证据核查，不是本轮重测。
- 入口：`web/ParcelRelations` → `ingestion/ParcelRelationImportService.prepareRun/executeRun/resume` → `reconciliation/ParcelRelationRepository`；启动 `ReconciliationRecovery.ready`。
- 目标：保留同步 HTTP 语义，修复任务创建竞争、租约执行权、恢复和完整输入依赖一致性。产品冲突策略未确认前不实施；完整读写闭包尚未审完。
- 允许范围：当前仅核查和文档；解除阻塞后，先完成源码/调用者/SQL/UI/测试全读并登记精确文件/方法白名单，再改业务代码。拟涉及上述三类及租户安全、相关源事实写者、下一未用迁移、测试，名单不是扩大授权。
- 禁止：RabbitMQ/Redis 安装或实现、异步 API（B 前）、旧迁移改写、无关重构、用户实例和数据库操作。INV-01～14 全部适用。
- 验收：MQ-01～08 与原复算/调整/案件/合同/安全回归、全量离线和普通账号浏览器；当前全部 NOT_RUN/BLOCKED，无新增 PASS。
- 环境：Java 21.0.11；Docker npipe 访问拒绝，无法确认容器/端口/role/volume，未连接任何数据库；不能用用户实例替代。
- 退出：上述验收通过、报告齐全、Git 门禁通过才允许实现 commit；当前不提交失败批次。
- 下一动作：确认 04-mq §3.2 产品策略并恢复 Docker 审批通道；只读核查隔离资源，再完成依赖读写闭包和失败测试。详见 handoff/S02.md。

### S01-C · 收口与安全回归（已完成）
- 批次 / 授权 / UTC：S01-C / 用户授权 S00+S01 / 2026-12-17T10:20Z
- base HEAD / branch / dirty：B 提交后工作树 / `main` / 干净
- 上一批：B PASSED（97 项 0F/0E/7S；合同 D01 + 16 项筛选浏览器）
- 业务入口：09 全部 MB 项与 BASE 全量
- 目标：同形查询旧 JDBC/new Mapper 三轮性能对照与 EXPLAIN/SQL 计数；无二级缓存/无写迁移/无生产双读/无 MQ Redis 的最终证据；handoff/S01.md 与证据索引
- 允许改动：仅测试与文档；如性能超阈且确认是本批引入，才做当前查询优化并复测
- 禁止：改业务语义、引入新依赖、降低原门槛
- 退出门禁：全量离线 + 真实普通账号浏览器 + 性能报告；commit `test(mybatis): close mixed persistence acceptance`

### S01-B · 合同版本列表迁移与筛选（已完成）
- 批次 / 授权 / UTC：S01-B / 用户授权 S00+S01 / 2026-12-17T09:20Z
- base HEAD / branch / dirty：A2 提交后工作树 / `main` / 干净
- 上一批：A2 PASSED（96 项 0F/0E/7S；浏览器 18 项）
- 业务入口：`GET /api/tariffs` → `ContractRepository.list`（只读）迁移到 `ContractVersionQueryMapper`；新增 `GET /api/tariffs/search`；`/tariffs` 页面筛选与翻页
- 目标：terms/previous_terms 保持 `::text` 字符串；evidence_reviewed 按当前版本与 terms_snapshot 等值；candidate/previous join 含 space；原排序 `start_date desc,revision_no desc,id`；筛选 carrier/contract/status/effectiveOn（起止日含端，不自动限定 PUBLISHED）；envelope 与分页契约同案件
- 允许改动：`contract/` 读模型与 DTO、`web/TariffController`、`workspace.js` tariffs 页、相关测试
- 禁止：合同写/审核/发布/撤回/附件/document task 迁移；计价选择改成分页结果；改状态机或重叠保护
- 测试 ID：MB-17～MB-20（含双合同、多修订、无 candidate、证据未复核、撤回、边界日期、跨租户、旧接口兼容）
- 退出门禁：定向 + 全量离线 + 合同普通账号浏览器；commit `feat(mybatis): migrate and filter contract version queries`

### S01-A2 · 案件筛选与稳定分页（已完成）
- 批次 / 授权 / UTC：S01-A2 / 用户授权 S00+S01 / 2026-12-17T08:05Z
- base HEAD / branch / dirty：A1 提交后工作树 / `main` / 干净
- 上一批：A1 PASSED（95 项 0F/0E/7S；在线 API 10 端点形状与 S00 全等）
- 业务入口：`GET /api/cases`（保留不变）+ 新增 `GET /api/cases/search`；案件页筛选区
- 目标：status（含旧 DISPUTE_SENT 别名）、空间内 tracking 精确、id 精确、submitted_by/created_by、时间范围（含边界与非法值）、稳定排序 `updated_at desc, id desc`、limit 1/50/200、offset 翻页无重无漏；筛选值经参数绑定且白名单校验；返回 `{rows,total,offset,limit}`
- 允许改动：`dispute/` 查询与 DTO、`web/Cases.java` 新增端点、`workspace.js`/`index.html` 案件页筛选与分页、相关测试
- 禁止：改 `/api/cases` 语义、改金额/状态机/权限、SQL 拼接、引入前端框架
- 测试 ID：MB-12～MB-16（含非法 status/时间、漏页、越权、只读角色）
- 退出门禁：定向 + 全量离线 + 案件普通账号浏览器；commit `feat(mybatis): add case filters and stable pagination`

### S01-A1 · 案件读模型等价迁移（已完成）
- 批次 / 授权 / UTC：S01-A1 / 用户授权 S00+S01 / 2026-12-17T07:05Z
- base HEAD / branch / dirty：A0 之后工作树 / `main` / 无用户改动
- 上一批：A0 PASSED（94 项 0F/0E/7S；JAR `1013BF58…A726`）
- 业务入口：`GET /api/cases`、`GET /api/cases/{id}` → `CaseApplicationService.cases/detail` → `CaseRepository.cases/detail` → 新 `CaseQueryMapper`
- 目标：列表/详情改由 MyBatis 显式 DTO + 显示适配器输出，Map 键/类型/时间/金额/空值/排序与 S00 快照一致；`eligible`、`caseSql` 写路径、`lockCase`、全部状态/权限动作不动
- 允许改动：`dispute/`（新增 mapper、DTO、适配器；`CaseRepository` 仅替换列表/详情读实现）、`src/main/resources/mappers/`、相关测试装配
- 禁止：写路径改 MyBatis、加迁移、改金额/状态/权限、`eligible` 改写、生产双查询
- 测试 ID：MB-07～MB-11（旧 SQL oracle 同数据对照 + 全链路）
- 退出门禁：定向 + 全量离线 + 案件普通账号浏览器；commit `refactor(mybatis): migrate case list and detail read models`

### S01-A0 · 租户安全混合持久层（已完成）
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

- 2026-12-17T07:54:30Z / S02-A / NOT_STARTED→BLOCKED（前置核查）/ `643d6451bc1e02b65caaae53739d4a01c3f18533` / 无业务源码变更、无新 tested tree / 本次授权已登记；互斥策略确认请求尚无回复；Docker 普通访问 permission denied，提权只读核查被自动审批服务 403 阻断、未执行 / 报告 `reports/tech-upgrade/S02-A/20261217-075430/summary.md`，恢复入口 `handoff/S02.md` / MQ-01～29 本轮无 PASS，B/C/D 未启动，无 commit/push。

- 2026-12-17T05:26Z～06:20Z / S00 / NOT_STARTED→PASSED / HEAD `8f87530` / tested tree=HEAD / `mvnw.cmd -B verify -Daudit.testcontainers=true` → 93 tests 0F 0E 7S；`Start-R4Preview.ps1 -Reuse` 8096 健康（JAR `D88F3BB6…062D`，库 `audit_r4_preview`，V34）；浏览器重跑 4 组（案件 R4-04-05、合同 R4-03-05、安全矩阵 R4-02-02、18 页溢出 R4-06-02）全部通过；API 10 端点与只读 EXPLAIN 快照落盘 / 证据 `reports/tech-upgrade/S00/20261217-053500/` / 失败：无；未复测 7 组历史浏览器与 7 项开关跳过按未验保留 / 下一步：S01-A0。
- 2026-12-17T06:20Z～07:05Z / S01-A0 / NOT_STARTED→PASSED / HEAD `0effb24`（源码树 8f87530+A0 diff）/ mybatis-spring-boot 4.1.0（Spring Boot 4.1.0、mybatis 3.5.19、mybatis-spring 4.1.0）；新增 `MyBatisPersistenceConfiguration`、测试探针与 `MyBatisPersistenceTest`（MB-00～06 真实 PG16 通过）；`verify` 94 项 0F/0E/7S；8096 重跑案件浏览器 12 步通过；JAR `1013BF58…A726` / 证据 `reports/tech-upgrade/S01-A0/20261217-054500/` / 失败修复：dataset 唯一键、断言集合、异常未断言、`classpath:` 空目录 → `classpath*:` / 下一步：S01-A1。
- 2026-12-17T07:05Z～08:05Z / S01-A1 / NOT_STARTED→PASSED / HEAD `76881ac` / `CaseQueryMapper`+4 行模型+`CaseRows` 适配器替换列表/详情 JDBC；`CaseReadModelParityTest` 旧 SQL oracle 与 Mapper 同数据逐字段（含键顺序、UUID、Timestamp、BigDecimal、allocations 计数、最新修订）全等；新增 `UuidTypeHandler`（mybatis 3.5.19 无内置 UUID 处理器）；`verify` 95 项 0F/0E/7S；在线 API 10 端点状态与形状与 S00 全等；案件浏览器 12 步通过；JAR `1F14B86C…39C6` / 证据 `reports/tech-upgrade/S01-A1/20261217-061500/` / 下一步：S01-A2。
- 2026-12-17T08:05Z～09:20Z / S01-A2 / NOT_STARTED→PASSED / HEAD `989caf7` / 新增 `/api/cases/search`（envelope、白名单、UTC 日期含端、ILIKE 转义、readSnapshot 同快照、`updated_at desc,id desc`）与案件页中文筛选/分页/深链接；`CaseSearchTest` MB-12～15 真实 PG16；浏览器 18 项（含 XSS、空页、400、旧数组）；R4 案件脚本的全局文本等待收敛到 `*-detail`/`#message`（断言未改）；`verify` 96 项 0F/0E/7S；JAR `B6F9E1F8…C16F` 与运行实例同哈希 / 证据 `reports/tech-upgrade/S01-A2/20261217-083000/` / 下一步：S01-B。
- 2026-12-17T09:20Z～10:20Z / S01-B / NOT_STARTED→PASSED / HEAD `312a686` / `ContractVersionQueryMapper`+`ContractVersionRow`+`ContractRows` 替换 list；新增 `/api/tariffs/search` 与页面筛选/翻页；`ContractReadModelParityTest` 旧 oracle 逐字段全等、effectiveOn 含端点、跨租户与撤权；D01 合同流程与 16 项筛选浏览器通过；线上 22 键及顺序与 S00 相同；`verify` 97 项 0F/0E/7S；JAR `E9484489…FB4B` / 证据 `reports/tech-upgrade/S01-B/20261217-093000/` / 失败修复：publish_check、边界预期、`box()` 括号、种子计数 / 下一步：S01-C。
- 2026-12-17T10:20Z～11:10Z / S01-C / NOT_STARTED→PASSED / HEAD `9affad2` / 新增门控性能对照（5000 案/1000 版本，20 预热+200 样本×3 轮：案件 Mapper p95 39.34/35.80/32.16 vs 旧 39.99/34.42/34.01；合同 12.66/12.09/12.33 vs 199.73 冷离群/11.91/11.73）与 MB-22 只读/无缓存/无双读/无 MQ Redis 检查；`verify` 99 项 0F/0E/8S（性能门控跳过）；4 组浏览器全通过；交接 `handoff/S01.md` / 证据 `reports/tech-upgrade/S01-C/20261217-102000/` / S01 阶段 PASSED，停止开发，等待 S02 授权。

- 2026-12-17T10:18Z / S02-A / IN_PROGRESS→READY_TO_COMMIT / base643d645 / tested production fingerprint924C3C315522D26C36E4EAB93DB7D2D3EB43C9624DBCF5F3B964F148F5260398 / 最终verify退出0（121/0F/0E/8S）、9组浏览器退出0、真实35→37升级及重启恢复通过；报告reports/tech-upgrade/S02-A/20261217-100610/summary.md SHA256 AD163528F61D71C5FE71A5D7189D3100DA0B1C3013322D8A31B5F1D3B5E92552，artifacts.sha256 SHA256 92A389C44DC6DA908113A659C0CBCFD28A22164896E93532A979CC7B2EC820E2（证据本地保存，忽略大文件，文档报告副本handoff/S02-A.md）。未授权LIVE/IDEA与原容量/性能门控项不计PASS，完整S02负载与故障留C/D。下一动作本地A提交、登记SHA、开B卡。

- 2026-12-17T13:19:27.6686069Z / S02-A PASSED / 实际commit07b99cd2303d4cded6f8aa05332cd851f8f61477；28个白名单文件，staged diff check通过，用户AGENTS与旧计划删除未暂存。S02-B IN_PROGRESS，工作卡handoff/S02-B-work-card.md；无MQ/Redis。

- 2026-12-17T13:21:32.7074610Z / S02-B IN_PROGRESS / base07b99cd / 已按卡实现V38持久dispatch表，真实PG契约red（缺表，exit1）→green（1项0F/0E/0S，exit0）。日志reports/tech-upgrade/S02-B/resume/test-results/dispatch-schema-{red,green}.log。仅该局部通过，无B完成提交；dispatcher/数据库额度/重试/202/UI与MQ-09～17整体尚未完成。恢复入口handoff/S02-B.md，下一动作持久调度Repository及原子业务接入，不启动C。

- 2026-12-17T13:39:13.7766761Z / S02-B IN_PROGRESS / 新增持久request Repository、V39租户容量锁、V40短事务跨JVM领取（全局2/租户1）、有界worker；真实dispatch-slots.log 3项0F/0E/0S；async-http.log 1项通过真实非owner runtime HTTP202→异步发布→重复200。已接confirm/resume/调整/重复全部prepare，事实与多input意图同事务，Controller 202/保留duplicate200，页面单轮询/多任务/停止和重试。原兼容回归首次34项2F：测试误将已发布重复当202、观察COMPLETED早于dispatch DONE；按明确202合同保留duplicate200且等待两边终态，async-compatibility-retest.log 34项0F/0E/1S。后续请求generation/重试/有界池等又有源码变更，不能用该旧局部结果作最终验收；正在verify-first-async.log，全量未结束、浏览器/故障/负载尚未验，禁止B完成提交或进入C。

- 2026-12-17T13:54:41.9255028Z / S02-B 白名单必要依赖修复 / MQ-10真实可选target确认入口尚未到达第二dispatch failpoint，HTTP400；diagnostic日志S02_FAILPOINT_RESPONSE显示“只能关联原始收费”。调用链confirmAdjustment(target=null)→resolveTarget→ParcelRelationRepository.resolveOriginal：SQL已约束rc.line_kind=ORIGINAL却未SELECT该字段，后续target.get(line_kind)为null误拒绝。只增加rc.line_kind投影，不改原始收费资格/金额/角色/状态机，保持原JOIN/space/排序；补多input第二意图失败整体回滚/恢复真实API测试。无新增产品决策。

- 2026-12-17T14:04:46.1461515Z / S02-B MQ-11真并发重复导入反例dispatch-identical-red.log：两个请求均在同一隔离DB插入dataset之前受控等待，释放后第二个从dataset ON CONFLICT得到已有dataset/input，却继续insertWarehouse，违反同input/shipment修订唯一键，HTTP500。最小修复confirm两处已有input分支统一锁input并复用原active/已发布结果，避免重写来源；不改hash、收费身份、金额、规则或状态机。同时request对已有活跃dispatch只复用，不抢有效执行租约；不是扩大产品范围。

- 2026-12-17T14:12:05.2174653Z / S02-B MQ-13浏览器真实网络中断反例 / s02-async-workflow-red.log：已排队且旧发布可见，但#message显示Failed to fetch而非中文提示。只修改pollRelations网络catch中文文案，不改变API错误/权限/资金；当前verify-final-db.log编译/资源复制发生于该JS修复之前，不能称该日志覆盖最终UI源码。后续最终同构建完整验证与浏览器复验，禁止此处计B完成。

- 2026-12-17T14:34:10.2253879Z / S02-B MQ-16真实SQLSTATE40001反例 / dispatch-real-transient-retest.log及临时TC只读实查：r=FAILED,error=CannotAcquireLockException,offset=500/1200；d=DEAD,attempts=1,EXECUTION_REJECTED，sequence=501。原A executeRun在故障状态/审计/告警原子落库后将非IllegalStateException包装为IllegalStateException；新worker只在直接DataAccessException分支识别，丢失内层瞬时分类。只补worker对cause链Transient/Recoverable DataAccess及限定SQLSTATE的识别，保留A外部错误语义、3次上限和checkpoint，不对任意Runtime自动重试。此前序列test_transient_row在运行角色bootstrap之后才创建，已单独给该测试序列USAGE/SELECT（前置assert无权限），未扩大生产runtime授权。最终源码变更后须重新全量/同构建浏览器，不能引用30502D JAR称已覆盖此修复。

- 2026-12-17T15:02:43.7994923Z / S02-B仍IN_PROGRESS / cause链瞬时分类修复后真实40001/500检查点/attempts2与1200无重复 green通过；最终全量verify-final-cause.log正在运行，生产源指纹6BBB21A17CBAF748C326F4619EABB525E2C012CB1FF265078E91772ED6DBF844。137当前用例尚待最终全量，旧136两轮不代替。恢复入口handoff/S02-B.md最新15:01UTC节；原普通实例未动，无B完成commit、无C/D启动，无外部授权阻塞。

- 2026-12-18T02:04:00.3386025Z / S02-B IN_PROGRESS / 核对真实HEAD仍07b99cd、无B暂存/commit；verify-final-cause.log退出0，137/0F/0E/8S，JAR39629F0A86F485AD0BFE5F7358DC64EFAE8A29C6EB1ADDCD9E14C55C36DE9A56已部署隔离8096/55441/V42。9组同构建浏览器退出0（async/关系/调整/互斥/案件/合同/安全/图片/账单表），旧async red退出1保留且不计PASS。尚缺最后真实重启浏览器、3轮DB baseline、证据收口与本地提交；C/D仍未启动。用户状态询问为继续任务中的核查，没有暂停/取消授权。

- 2026-12-18T02:05:57.6945421Z / S02-B验收环境接续 / 最后重启浏览器在隔离预检查发现DockerDesktopLinuxEngine管道不存在，退出1、未进入业务造数；已保存faults/recovery-environment-unavailable*，不计PASS。自主从已安装DockerDesktop用户目录隐藏启动，恢复29.8.2；只读核对原audit-r4-preview-pg标签r4-isolated、127.0.0.1:55441、原volume236928c...仍在，8096无监听。用相同Jar39629F0...调用Start-R4Preview -Reuse，未清库/重建volume，未触及8086/8087。继续最后重启验收与DB基线，无需重新授权。

- 2026-12-18T02:12:36.9561603Z / S02-B IN_PROGRESS→READY_TO_COMMIT / MQ-09～17验收完成；最终137项0F/0E/8S、10组同构建普通账号浏览器退出0，3轮×5次1200票DB基线成功0错0超时，提交P95 1778.782/1520.831/494.076ms，端到端P95 5758.369/4622.043/2582.351ms（含观察延迟，不替代十万票，不称生产容量）。正式报告summary.md SHA047DCD77D19692DF1217D98F9C263F3D451E2DCF56EDDF85893FE8D3E1BD8FA0；artifacts.sha256 SHA46588DC798DE31ED7DE7768CBC6C466455CF2599FCC5E5155FEF62EC4650BFB1；副本handoff/S02-B-report.md。main仍base07b99cd，无B commit。下一动作显式暂存、核查diff/秘密/源一致、本地B提交，再开C卡。

- 2026-12-18T02:16:00.9598630Z / B PASSED / 实际commit 551a8dca335d5c6d0f2b82a5f94f86f7a32345b9；staged40文件与工作卡清单一致，生产源码逐文件与tested-source一致，diff --check通过，用户改动未暂存。C开卡handoff/S02-C-work-card.md，尚无C验收PASS。

- 2026-12-18T02:36:27.5262377Z / C IN_PROGRESS / 首次完整verify退出1、7:50；S01阶段AMQP缺失快照断言与当前S02授权冲突，及真实pause确认超时34.89s，两项均保留失败XML。已最小调整旧阶段断言范围，补握手/channel RPC超时，正在timeout-and-late-confirm.log定向复验；C尚未通过，不进D。

- 2026-12-18T02:42:20.5990279Z / C IN_PROGRESS / timeout-and-late-confirm-retest.log 12项0F/0E/1S，Rabbit10项全部通过。随后逐04-mq §5.2补真实broker积压/空队列/未知状态观察与有限修复，避免有积压时按时间重复发布；当前verify-final.log为变更前093766...源码，只计中间证据。待当前命令结束，执行新对账反例与新源码完整回归；C不提交，D未开始。

- 2026-12-18T02:51:04.8163833Z / C IN_PROGRESS / 新backlog-reconciliation.log 10项0F/0E/0S；093766...中间版完整148项0F/0E/8S已归档，不计最新源门禁。最终冻结04FAFAB530F13EDA308F4F28C25A9103508A77451E11C54735B18100628CAFAC，reports/tech-upgrade/S02-C/20261218-024731，verify-frozen.log正在运行；尚无C浏览器/提交。技术选择与已验证/待验证边界见handoff/S02-C-transport-decision.md。

- 2026-12-18T03:03:52.9627355Z / 用户调整本Agent停止边界：‘完成S02C之后就停止，然后撰写交接报告，进行S02-A到S02-C的收尾，S02-D我会交给其他agent去做’。本Agent只完成C剩余验收/本地提交及A～C正式交接，不启动D、不派发Agent、不进入Redis；S02整体不得标PASSED。D接手人以后续用户指令和本台账接续。

- 2026-12-18T07:08:53.9182900Z / C READY_TO_COMMIT / 完整verify148项0F/0E/8S + 同源/JAR新增后Rabbit整类11项0F/0E/0S，去重149非单次分母；14组普通账号最终均退出0，初次失败归档。V45/non-owner/rabbit，93 dispatch DONE与93 Outbox SENT，在途/ready/unacked0。正式报告reports/tech-upgrade/S02-C/20261218-025940/summary.md SHAAE2321D93EF3690E340C30C65972598A040736DE6916DBD258DBD3D0C6E76F3B；artifacts.sha256 SHA1779FF301008DDE228F6C3ABA7AB3F73E7CFFE280508CC886695E60BDFF9034B；doc副本handoff/S02-C-report.md。35文件diff/秘密/源一致预检通过，待显式staged检查及本地C提交；随后按用户要求A～C正式交接/文档提交并停止，D不启动。

- 2026-12-18T07:11:41.6135018Z / C PASSED / 实际实现commit037282882fb865ea1ac27783900a9f4ff4675273，35文件/暂存tree/已测主源对应，未amend/push/merge。最终报告summary SHA728A688F5D078D25A78265F5D4DAF7EB1A239A3A06C2C54EF09FB29DEE0A1AEC、artifacts.sha256 SHA046DC42F1E4236C8C3AC8FDD0CE7E7BD85F1209EE54A7CDC0242DDDB7ABCD9F4（补录实际commit/tree后重新归档，早期READY哈希保留为历史）。正式A～C交接handoff/S02-A-C-handoff.md，根HANDOFF/05只补入口。当前仅纯文档收尾待提交；D NOT_STARTED，按用户要求本Agent结束，S02整体未完成。

- 2026-12-18T07:12:58.7427277Z / A～C正式收尾 / 正式交接、真实A/B/C SHA、C报告最终哈希、根入口索引随本纯文档提交归档；本提交自身SHA由git log核对，不自引用、不amend。主代码与已测Jar无变化，按07规则不重复同源测试。用户AGENTS/计划迁移及本机证据/凭据边界已明确；本Agent按用户要求在C结束，D NOT_STARTED且工作卡未开，S02整体未完成。下一动作仅由后继Agent结合用户D指令按handoff/S02-A-C-handoff.md接续。

- 2026-12-18T07:16:16.1783183Z / A～C交接环境补正 / 交接提交54c17633d9d3e661858928585a68de5e45df09d6后只读复核失败：Docker named pipe不存在、PID16340消失、8096无监听，原因未知。当前STOPPED/UNAVAILABLE，不将验收快照冒充当前在线；未删容器/卷。C真实验收/实现0372828维持，D未启动，补环境恢复步骤及记录。最新summary SHA95308B81C233E15B129BEA1E94CF8619F653A15EB409E3F41725A26BCAFA5E74，artifacts SHACE03220005F3244F461FEDCCA0697D691D7E238CFCBA9B8E67B63884294E5A44；纯文档事实补正，非新增业务或验收PASS。

- 最终文档EOF格式检查修正（不改变测试结果）：summary SHAD334422248165BC7A57376E2BABED0F2F8B40CC434EA1997364B220BA533D4D4；artifacts.sha256 SHA5B90215A019E9DAF3FC19071E3B8C28F3C1B8E27B7FFEC49B0E37368DD8723EB。环境停止事实、C实际SHA及D未开始不变。

- 2026-12-18T19:20+08:00 / S02-D IN_PROGRESS→READY_TO_COMMIT / base `8a850d39e608395aa1ac79bd7e5d476d8cb2bfa4` / 最终 JAR `7DA00512FB3232D16C8243888C38D02644A3FAE264AFBCE542EC47549200FFC3`；最终 verify exit 0（152 tests/0F/0E/8S）；16 场景真实多进程集群 16/16 exit 0；Compose 隔离部署 4 项检查通过；14 组普通账号浏览器 14/14 exit 0；性能三轮 1200 票 submit P95 降幅 DB 64.93%/Rabbit 69.04%、execution P95 -13.53%/-0.12%，十万票执行 137.8/169.1/171.5s（历史 113.8s/≤60s 未达保留）。新增前向 V46/V47/V48（V1–V45 冻结）；真实缺陷修复：V47→V48 租户级 dispatch horizon 对齐、worker fencing 失去执行权跳过 finish 交恢复链、health 超时与角色隔离。首次 verify 1F/25E、集群 lease-expiry/broker-restart 首跑失败及修复日志均保留。证据 `reports/tech-upgrade/S02-D/20261218174500/`（summary.md/commands.txt/artifacts.sha256）；报告 `handoff/S02-D-report.md`、阶段交接 `handoff/S02.md`。未暂存用户 AGENTS.md 与 docs/v2_plan 其它迁移；下一动作显式暂存本批文件、staged diff/秘密检查并本地实现提交 `test(mq): verify redelivery leases and workload isolation`，随后纯文档补录真实 SHA/PASSED，停止不进入 S03。

- 2026-12-18T19:36+08:00 / S02-D READY_TO_COMMIT→PASSED / 实际实现 commit `8f21e1a5093bb4ef783159ed0de5970ab0a3cea3`（45 文件，`git diff --cached --check` 通过，无敏感信息，用户 `AGENTS.md`、`v2_plan/` 迁移与 docs/v2_plan 其它未跟踪文件未暂存，未 amend/push/merge）。S02-A～D 全部 PASSED；本纯文档提交仅补录真实 SHA、报告/交接状态与台账索引，不改主源码/JAR/测试，按 07 不重复同源回归。按用户要求停止，不自动进入 S03/Redis；S03 启动条件见 `handoff/S02.md` 第 6 节。

- 2026-12-18T11:26Z / S03-A IN_PROGRESS→READY_TO_COMMIT / base `beb968ed3d9b750956138e0bd066278508de9d46` / 新增 `scripts/sample-s03a-resources.mjs`、`handoff/S03-A-decision.md`、`handoff/S03-A-report.md`、`handoff/S03-C-work-card.md`；无生产源码/迁移/依赖变更。隔离 PG + 真实 JVM 8099/8100 实测：detail 3 轮×60 固定分布 0 错误、P95 73.85/65.70/61.29 ms、29.00～29.02 语句/请求、storedTotals 1 条/请求 0.238 ms 占 SQL 时间 1.05%，EXPLAIN 0.070/0.101 ms，fallback 16.273/1098.705 ms；statistics 仅 completeRun/legacy AuditBatch 写入，V23 不保护 statistics（runtime UPDATE 实测成功并回滚），状态改写被拒；两 JVM 各 20 允许+1 拒绝、fake model 40 次，IP 上限 20 被突破 2 倍。决策：缓存 NO-GO→S03-B NOT_NEEDED，共享配额 GO→S03-C 待开工。证据 `reports/tech-upgrade/S03-A/20261218112602/`（summary.md、commands.txt、performance/s03a-sampling.json、artifacts.sha256）。下一动作：显式暂存 S03-A 文档/脚本并本地提交 `docs(redis): record cache and shared quota feasibility`，随后纯文档补录 SHA/PASSED 并开 S03-C。

- 2026-12-18T11:30Z / S03-A READY_TO_COMMIT→PASSED / 实际交付 commit `ad883fd0bd961418ced8c7fde7b6756c42023575`（5 文件显式暂存：脚本 + 台账 + ADR + 报告 + S03-C 工作卡；`git diff --cached --check` 通过；无生产源码/迁移/依赖；用户 `AGENTS.md` 与 docs/v2_plan 迁移未暂存；未 amend/push/merge）。S03-C 开卡 `handoff/S03-C-work-card.md`，状态 IN_PROGRESS；本纯文档提交仅补录 SHA 并开 C 卡，不改主源码/JAR/测试，按 07 不重复同源回归。下一动作：S03-C 依赖兼容核查、隔离 Redis 与失败反例，再最小实现。

- 2026-12-18T12:10Z / S03-C READY_TO_COMMIT→PASSED / 实际实现 commit `b51057bf95987bc09116f0fe78b95ddf3cf812d5`（14 文件显式暂存：pom/application.properties/V49/quota-core.lua/SharedQuotaStore/SharedModelQuota/DemoQuota/AuditApplicationService health/SharedModelQuotaIntegrationTest/MixedPersistencePerformanceTest/accept-s03c-quota.mjs/S03-C 两份 handoff/台账；`git diff --cached --check` 通过；无敏感信息；用户 AGENTS.md 与 docs/v2_plan 其它迁移未暂存；未 amend/push/merge）。S03-D 开卡 IN_PROGRESS；本纯文档提交补录 SHA 并开 D 卡，不改主源码/JAR/测试，按 07 复用同源码 162 tests 与 16 组验收证据。

- 2026-12-18T12:06Z / S03-C IN_PROGRESS→READY_TO_COMMIT / base `ad883fd` / 实现：`pom.xml`（spring-boot-starter-data-redis 4.1.3/lettuce 7.5.2）、`application.properties`（quota mode 默认 local、key-secret、Redis 200ms、无真实凭据）、`SharedQuotaStore.java`、`SharedModelQuota.java`、`DemoQuota.java`（local 原算法/文案不变，shared 委托）、`redis/quota-core.lua`（Redis TIME + 单 hash `freight:{modelquota}` + HMAC 摘要 key + UTC 日 150/5/20/冷却 5000ms + TTL 次日+3600）、`V49__model_quota_day_control.sql`（独立工作卡 `S03-C-control-marker-work-card.md`，全局控制表/强制 RLS）、`AuditApplicationService.health` 增 `quota/quota_mode`、新增 `SharedModelQuotaIntegrationTest`（9 用例真实 PG16+Redis7）、更新 `MixedPersistencePerformanceTest` 两条与授权冲突的 Redis 类不存在断言为 S01 读仓库不引用 Redis/Lettuce（保留无缓存断言，依据 ADR-S03-01）、新增 `scripts/accept-s03c-quota.mjs`。全量 verify：162 tests/0F/0E/8S BUILD SUCCESS（`reports/tech-upgrade/S03-C/20261218120608/test-results/verify.log`）。两 JVM 验收 exit 0（16 场景：160 并发全局恰 150、fake model 150；IP 20 共享且伪造 XFF 无效；冷却 5.15s；模型失败仍计数；CLIENT PAUSE 超时 fake 0；Redis down/策略/AOF/内存拒绝 fail-closed；AOF 重启计数保留；DEL 数据丢失阻断；PDF 原件 fallback 字节一致；指标/日志无原始 session/IP；local 无 Redis；缺密钥/非法模式 fail-closed）。JAR `9B0825B74A3352E05ED0D796ADBC17FDA9DC716D813B190EAB14E00FA64B5B49`；证据 `reports/tech-upgrade/S03-C/20261218120608/`（summary.md、commands.txt、quota/acceptance.json、dependency-tree.txt、artifacts.sha256）；报告 `handoff/S03-C-report.md`。下一动作：显式暂存并本地提交 `feat(redis): enforce shared model call quotas`，纯文档补录 SHA/PASSED 并开 S03-D。

- 2026-12-18T12:37Z / S03-D IN_PROGRESS→READY_TO_COMMIT / base `9c37030c60628a2a5db94e2fd090851ae8835bc7` / 实现/部署提交 `6dd24249a4c1cea0a181d6575d87779d572c6cf5`（tree `0d55dd939b6b65222e4b7f11a523c7a2c8d90c6e`，10 文件显式暂存：`.env.example`、`README.md`、`compose.s03.yml`、`scripts/{accept-s02-async-workflow,accept-s02-input-guard,isolated,r4-isolated,reconciliation-wait,verify-s03-compose}.mjs`、`SharedModelQuota.java`；`git diff --cached --check` 通过；无真实凭据；用户 `AGENTS.md` 与 `v2_plan/`→`docs/v2_plan/` 迁移未暂存；未 amend/push/merge）。最终 JAR `E85CB33A6E92E3ACDCF8CD5FA1108EB53DCF6190FAD3194D714C03FBBD9685F6`；全量 verify 162/0F/0E/8S；两 JVM 16 场景 exit 0；Compose 8 项检查通过（两容器共享 total 1→2、停 Redis degraded/400、重启 AOF 2→3、显式 local 回退 503 且 total 3、卷保留）；14 组浏览器 14/14 exit 0。发现并修复 `SharedModelQuota.readiness()` Redis 故障后缓存 ready 缺陷与 `reconciliation-wait.mjs` 异步谓词未等待测试缺陷（均保留修复前后证据/记录）。证据 `reports/tech-upgrade/S03-D/20261218123712/`（summary.md、commands.txt、compose/verification.json、quota-repeat/acceptance.json、test-results/verify.log+surefire、browser/summary.json 及 14 组、artifacts.sha256）；报告 `handoff/S03-D-report.md`、工作卡 `handoff/S03-D-work-card.md`、阶段交接 `handoff/S03.md`。下一动作：显式暂存文档/报告/台账并本地提交 `docs(redis): close measured resource governance acceptance`，纯文档补录 SHA/PASSED 后停止，不进入 S04。

- 2026-12-18T12:40Z / S03-D READY_TO_COMMIT→PASSED / 文档收尾 commit `4b10d98c16b6999c5b1d1619835303df7e384f2c`（4 文件显式暂存：`08-ledger.md`、`handoff/S03-D-report.md`、`handoff/S03-D-work-card.md`、`handoff/S03.md`；`git diff --cached --check` 通过；无源码/JAR/测试变更，按 07 复用同源证据）；实现/部署 commit `6dd24249a4c1cea0a181d6575d87779d572c6cf5`。报告 `handoff/S03-D-report.md` SHA256 `18840C83FFA955E96B3D1FCB7CBD79F2ADFBCADA427BAF057F4FBABE119D1B14`；工作卡 `handoff/S03-D-work-card.md` SHA256 `13E7A7F7B29329A26D90A2BE8EBBCFC8EE88739EC8CD115BB07E7E942BF560FA`；证据 `reports/tech-upgrade/S03-D/20261218123712/summary.md` SHA256 `332E7569DE33451A190EECC1F437874F9E39A516EE6F7F575EF0DFE21B427FD7`、`artifacts.sha256` SHA256 `2963D1EC2BED89E40DDEE2AFFC7E97804C65E67B4950364A39D3FAD09B758610`。S03-A PASSED、S03-B NOT_NEEDED、S03-C PASSED、S03-D PASSED，S03 阶段 PASSED；本纯文档提交仅补录真实 SHA 与状态，不改主源码/JAR/测试，未 amend/push/merge。按用户要求停止，不进入 S04（S04 未授权）。
