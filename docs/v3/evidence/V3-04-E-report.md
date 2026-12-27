# V3-04-E 报告：默认切换、普通账号链路、1/2/4 执行者与回退

- 批次：V3-04-E（`docs/v3/phases/V3-04-audit/spec.md` 04-09、04-10）
- 证据目录：`reports/v3-microservices/V3-04/E/20261227T101703Z/`（`matrix.json`、进程日志、浏览器截图、`offline-verify.log`）
- 驱动脚本：`work/v3-microservices/E/lib.ps1`、`work/v3-microservices/E/multiprocess.ps1`、`work/v3-microservices/E/browser-flow.mjs`
- 结论：E 主链路一次完整运行全部通过（`matrix.json.failure = null`），并暴露修复 6 个实现缺口；全量离线回归见第 6 节。

## 1. 授权与环境

- 用户授权：启动隔离环境执行 E（承接 V3-04-C3/C4/D），完成后门禁本地提交，不 push。
- 隔离资源：容器 `audit-v3-04-e-pg`（PostgreSQL 16，宿主端口 55448）、`audit-v3-04-e-mq`（RabbitMQ 4.4.2，宿主端口 56799），均带 `audit.scope=r4-isolated` 标签，运行结束即删除。
- 库：宿主 `platform_v3_04_e`（Flyway V1～V51，owner 引导）、identity/document/audit 各自独立库；运行账号 `e04_runtime`/`audit_runtime` 非属主，audit 运行前撤除 8 个宿主身份函数的运行时权限。
- 进程：identity 8098、document 8097、audit 8095（web `all` + 按需 `worker`）、gateway 8099、过渡单体 legacy-host 8190（PID 隔离，未触碰用户 8086/8087 实例或 `local-runtime/pg-password.txt`）。
- 模型调用关闭（`DEEPSEEK_API_KEY=''`），未发生真实外发、付费调用或推送。
- 宿主 `audit.remote.enabled` 默认 `true`（用户既有决定）；测试基座仍固定 `false`，远程模式由用例显式构造。

## 2. 主链路结果（默认远程模式）

| 检查 | 结果 |
|---|---|
| gateway 三个上游健康 | `UP`（host/document/identity） |
| 四个普通账号注册/登录 | `e04o_/e04r_/e04l_/e04x_` 均 200；越权切换 403 |
| 合同发布 | 附件上传 → 7 个费率字段映射 → 送审/复核/发布 `PUBLISHED` |
| 关系预览/导入 | `shipments=2,charges=2`，摘要 `68b8a9c02196` |
| audit 关系复算 | `COMPLETED 2/2`（2.04s，DB 调度，非内联） |
| 关系详情页与批次快照 | 经 gateway 渲染与读取通过 |
| 账单表上传/幂等/确认 | 3 行 `READY`；重复上传 `duplicate=true`；确认后复算 `COMPLETED 2/2` |
| 旧数据集 Spring Batch | 样例数据集 → 批次 `COMPLETED`，`/results` 队列 252 行，运单详情 200 |
| 普通账号浏览器 | 登录 → 切换企业空间 → 合同页见 `C-E04` → 关系页见复算记录与 `CN001` → 数据集队列页 → 运单详情页 → 390 视口无横向溢出 → 企业页 |
| audit 停机 | 合同/关系/详情/页面均 503；宿主 6 张 audit 本域表行数不变（全 0） |
| audit 恢复 | 合同列表恢复 200 |
| 切换后回退（`audit.remote.enabled=false`） | `/api/tariffs`、`/api/relations`、`/api/workspace` 均 200；宿主未写 audit 表；audit 侧 `audit_run=3`、`shipment_result=252`、`charge_line=5` 前后一致（无双写） |
| 恢复远程模式 | 新会话切换企业后合同列表 200，进入执行者实验 |

浏览器证据：`browser/browser-tariffs-1366.png`、`browser-relations-1366.png`、`browser-results-1366.png`、`browser-shipment-1366.png`、`browser-results-390.png`、`browser.json`。

## 3. 1/2/4 执行者与 Rabbit 实验

方法：每轮同一企业空间内连续导入 6 个关系批次（各 1 票、1 条基础费），轮询 `/api/relations/runs/{run}` 至终态；期间每 120ms 交替发起合同列表混合查询并采样 `pg_stat_database.numbackends`。

| 配置 | 轮次 | 提交/完成 | 吞吐（票/s） | p50（s） | p95（s） | 最大连接 | 顺序重试 | 源事实 409 |
|---|---|---|---|---|---|---|---|---|
| 1 执行者 | 3 | 18/18 | 0.44 / 0.83 / 0.62 | 7.05 / 6.47 / 5.11 | 13.56 / 7.23 / 9.74 | 9 | 1 / 0 / 1 | 1 / 1 / 0 |
| 2 执行者 | 3 | 18/18 | 0.78 / 0.83 / 0.85 | 6.85 / 6.50 / 5.04 | 7.65 / 7.23 / 7.02 | 17 | 0 / 0 / 0 | 1 / 1 / 0 |
| 4 执行者 | 3 | 18/18 | 1.06 / 1.20 / 1.20 | 5.50 / 4.89 / 4.89 | 5.65 / 5.02 / 5.01 | 33 | 0 / 0 / 0 | 0 / 0 / 0 |
| Rabbit 2 执行者 | 1 | 3/3 | 0.61 | 3.60 | 4.96 | 17 | 0 | 0 |

- 每轮 6 个批次全部 `COMPLETED`、`chunk_offset=total_units`、`reconciliation_dispatch` 全部 `DONE`、`charge_assessment` 恰 6 行（每票一行，无重复发布）；混合查询全部 200、错误 0。
- 资源口径：本实验为**增配资源**对照（每个 JVM 独立连接池、独立堆，连接数 9→17→33），不是固定总资源对照；因此收益只能描述为「随进程数与连接数增加的边际收益」。
- DB 瓶颈：claim 函数有全局 `CLAIMED>=2` 上限（每个 space 同时只允许一个活动批次），所以 1/2/4 进程的**实际并行执行上限恒为 2**。吞吐提升（0.83→0.85→1.20 票/s，4 进程相对 2 进程 +41%）来自减少 claim 空转与排队等待，而不是并行度线性扩展；连接数近乎线性增长（+94%）而吞吐亚线性，说明当前瓶颈在数据库侧（全局占用上限 + 每次导入的保守源事实写入锁）。
- 顺序重试：`fencing_token>1` 且该批次存在 `PARCEL_RELATION_RUN_FAILED` 事件（上一代执行已结束、事务已提交后才重新领取）。本批共出现 4 次，均为**先失败后重试成功**，结果行数与摘要与单次执行一致；未出现「无失败记录的重复执行」（`unsafeRetries=0`）。原因见 4.3。

## 4. E 暴露并修复的实现缺口

每个缺口均按「失败断言 → 调用链 → 必要性 → 最小修复 → 补测」处理，未扩大产品范围。

### 4.1 宿主远程写合同草稿/更正 400「无法序列化结果」

- 失败断言：合同草稿创建/更正返回 400，`detail=无法序列化结果`。
- 调用链：`TariffApplicationService.draft/revise` → `AuditServiceClient` → audit `/internal/audit/tariffs`。
- 根因：远程分支把 `terms` 对象直接交给宿主 `Json` 序列化，宿主 Json 未注册 `JavaTimeModule`，`LocalDate` 字段序列化失败。
- 修复：远程分支写 `terms.toJson()`（已是 ISO 文本），不再二次序列化。
- 补测：`legacy-host/src/test/java/.../contract/ContractDraftRemoteTest.java`（HttpServer 断言 `from/through` 为 ISO 文本）。

### 4.2 宿主 → audit 多部分头缺引号

- 失败断言：费率附件上传后 audit 收到空文件名/解析失败。
- 修复：`AuditServiceClient` 的 part 头改为 `name="<part>"; filename="<name>"`。
- 补测：`AuditServiceClientTest.multipartPartsCarryThePartNameAndFilename`（Stub 记录 `lastBody` 断言头完整）。

### 4.3 并发导入的保守源事实互斥（保留行为，不改产品语义）

- 现象：2/4 执行者下，同一空间同时导入 6 个批次时，部分导入返回 409「相关源事实正在更新或复算」，或数据库侧同名守卫报错，导致该批次首代执行失败。
- 处理：**这不是缺陷**，是 `AGENTS.md` §4 要求的保守源事实互斥。驱动脚本对 409 做有限重试；首代失败由调度把 dispatch 置回 `READY`，下一代执行再成功（`attempts=2`，`fencing_token=2`）。
- 证据：`audit_event` 中 `PARCEL_RELATION_RUN_FAILED` → `RECONCILIATION_DISPATCH_FINISHED(state=READY)` → `PARCEL_RELATION_EXECUTION_CLAIMED(token=2)` 的顺序；PostgreSQL 容器日志同时刻 `ERROR: 相关源事实正在更新或复算，请稍后重试`。分块提交以 `fencing_token` 为条件，失败代无法提交半批结果。
- 结论：不修改互斥语义；实验断言改为「无失败记录的重复执行 = 0」。

### 4.4 audit 合同查询误读宿主表

- 失败断言：合同列表/搜索在 audit 侧 500（`tariff_candidate` 列不存在）。
- 修复：`ContractVersionQueryMapper.xml` 只读 audit 自己的 `tariff_candidate_ref` 投影，`source_filename` 置空。
- 补测：`AuditContractApiTest.listAndSearchReadOnlyTheAuditCandidateSnapshot`。

### 4.5 audit 缺少调度注解，DB 调度从不触发

- 失败断言：关系导入后 run 长期 `QUEUED`，`reconciliation_dispatch` 无人领取。
- 修复：`AuditServiceApplication` 增加 `@EnableScheduling`（DB 调度依赖 `@Scheduled` 轮询）。
- 补测：`AuditSchedulingWiringTest`（注解存在 + `ReconciliationDispatchWorker.poll` 带 `@Scheduled`）。

### 4.6 账单确认 500：调整行缺 `created_by`

- 失败断言：账单确认返回 500，`created_by` 违反非空约束。
- 修复：`ParcelRelationRepository.pendingAdjustment/batchPendingAdjustments` 增列 `created_by`，批量路径用 `Arrays.copyOf` 追加 `tenant.actor()`。
- 补测：`ClaimAdmissionTest.pendingAdjustmentPersistsTheConfirmedActor`、`batchPendingAdjustmentsPersistsTheConfirmedActor`（kind 用 `ORIGINAL` 满足 `charge_adjustment_source_kind_fk`）。

### 4.7 隔离环境自身的两处修正（不入产品代码）

- RabbitMQ 容器须 `--tmpfs /var/lib/rabbitmq:rw,mode=1777`，且**不能用 `rabbitmq-diagnostics` 早探**：prelaunch 阶段以非 root 生成 `.erlang.cookie` 会与 entrypoint 争用导致 `eacces`。改为轮询容器日志 `Server startup complete` 后再 ping。
- PowerShell 恢复环境变量须用 `Remove-Item Env:`（`SetEnvironmentVariable($null)` 会留下空串，`AUDIT_RECONCILIATION_MODE=''` 使宿主启动失败）；脚本再加运行锁 `run/e.lock` 防止并发实例互相删容器。

## 5. 验收映射

| 验收 | 证据 |
|---|---|
| 04-09 单写切换与新写后回退对账、旧写者停用 | 第 2 节停机 503 + 宿主表不变 + 回退三接口 200 + audit 行数前后一致 |
| 04-10 同源回归、普通浏览器、真实多执行者 | 第 2 节浏览器八步、第 3 节 1/2/4 执行者 × 3 轮与 Rabbit 2 执行者、`offline-verify.log` |
| 04-10 吞吐/延迟/错误/DB 瓶颈/实际收益 | 第 3 节表格与瓶颈分析 |
| 04-10 固定总资源/增配资源说明 | 第 3 节「增配资源对照」口径说明；未做固定总资源对照，不宣称固定资源结论 |

## 6. 全量离线回归

见 `reports/v3-microservices/V3-04/E/20261227T101703Z/offline-verify.log`：

- 命令：`$env:DOCKER_HOST='tcp://127.0.0.1:2375'; mvn -B clean verify "-Daudit.testcontainers=true"`（relay 由 `work/v3-microservices/C/docker-relay.ps1` 启动）。
- 结果：**BUILD SUCCESS**；295 测试、失败 0、错误 0、跳过 8（legacy-host 203/跳过 8、document 33、identity 14、audit 39、gateway 6）。
- 说明：首次运行因 Docker relay 未启动导致 84 个 Testcontainers 用例 `IllegalStateException: Previous attempts to find a Docker environment failed`（环境原因，非代码失败）；启动 relay 后同命令通过，日志以通过那次为准。
- 提交：`e49ba84`（115 文件，+12374/−82；暂存树 `6348e05f…`），提交前对空白修复后的 audit 模块复验 `39/39` 通过。

## 7. 未完成与风险

### 7.1 未覆盖项（按 plan.md 出口字面核对，留待 V3-05/后续决策）

以下项**没有运行级证据**，本报告不以现有测试或配置代替完成，统一标注为未覆盖：

| 来源 | 未覆盖项 | 现有证据边界 |
|---|---|---|
| V3-04-D 出口 | 取消（cancel）与发布竞争的专门用例 | 仅有 `interruptedChunkResumesFromCheckpointWithoutRatingTwice`（注入失败→`FAILED`→`resume`），未覆盖「取消请求与分块发布同时发生」 |
| V3-04-D 出口 | 旧执行者（旧 `fencing_token`）提交被拒的专门用例 | 分块 SQL 带 `fencing_token=?` 条件，但无「旧令牌进程在租约被接管后提交→0 行」的用例 |
| V3-04-D 出口 | 撤权（运行中权限失效）用例 | 仅在 D 报告说明有 `AccessDeniedException` 分支，无运行用例 |
| V3-04-D 出口 | 真实 PG+MQ 下的多 JVM 取消/重投/版本错，以及**原 S02 故障矩阵复跑** | E 只跑 Rabbit 正常路径 3/3；宿主旧 Rabbit/Async 用例仍只覆盖旧实现 |
| V3-04-E 出口 | 隔离数据「全迁」（含合同原件、账单原件、附件归属等全量数据） | 仅有 C4 的 15 张 audit 本域表副本 + 行数/金额/摘要对账；原件类数据未纳入迁移演练 |
| V3-04-E 出口 | 「关闭原计算者与扫描」到停用级 | 仅配置级：宿主 `AUDIT_REMOTE_ENABLED=true` + `--audit.reconciliation.dispatch-enabled=false`；旧本地计算路径保留且可回退（这是回退要求，非删除） |
| V3-04-10 | 固定总资源对照 | 只做增配资源（连接 9/17/33），已如实标注 |

处置：以上 7 项不在本阶段补做，留待 V3-05 或后续决策（补故障注入批次 / 明确降级为测试级验收 / 定义停用与全迁范围）。

### 7.2 已知风险（不改产品语义）

1. 保守源事实互斥在突发并发导入下会产生 409/首代失败重试；这是有意语义，但会把 p95 拉高（本轮最高 13.56s）。是否需要对外暴露更明确的排队提示属于产品决策，未擅自改动。
2. 回退演练只验证旧读路径与「不双写」，未在回退状态下继续写入后再前滚（需新的数据迁移授权）。
3. 未触碰用户 8086/8087 实例、未推送、未部署；真实文档与凭据未入库。
