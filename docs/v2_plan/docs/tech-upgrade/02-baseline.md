# S00 基线冻结与源码地图

## 1 上传快照的已核对锚点
根包 com.example.freightaudit（下表路径相对此包）；实际开发必须以本地 git HEAD 再核查。上传 ZIP 注释 SHA 8f8753091105ca6db68213b3e232cd079d940c7d，不是运行构建 SHA。pom 为 Java21 / Boot4.1.3 / Spring AI2.0.3；迁移最高 V34；原报告文件未随源码包完整提供。不可将历史报告数值标为本次测量。
| 子系统 | 入口、关键方法 | 必读关联 |
|---|---|---|
| 案件 | web/Cases GET /api/cases、/{id}、/eligible；dispute/CaseApplicationService.cases/detail/eligible/actions；CaseRepository.cases/detail/eligible/caseSql/decorate/lockCase | V19、V12、V9；workspace.js casesPage/caseDetail/casePanel |
| 合同 | web/TariffController GET /api/tariffs；contract/TariffApplicationService.list；ContractRepository.list/reviewDetails/lock/publish | V4/V15/V16/V22；workspace.js tariffs/字段证据与附件 |
| 租户 | security/TenantDatabaseConfiguration.tenantConnections、TenantDataSource.inWorker/scoped、TenantTransactions.read/write/readSnapshot、TenantAccess.current/revalidate/worker | RuntimeDatabaseGuard、RuntimeDatabaseProvisioner、V9/V10及全部相关 RLS 迁移 |
| 复算 | web/ParcelRelations；ingestion/ParcelRelationImportService.confirm/prepareRun/executeRun/resume/cancel/runStatus/detail/recalculate/confirmAdjustment/rejectAdjustment/reviewDuplicate | ParcelRelationRepository.startRun/claim/lockRun/commitChunk/completeRun/failRun/cancelRun/recoverRuns、ReconciliationRecovery.ready、V23/V24 |
| 模型/限流 | security/DemoQuota.acquire；contract/ContractExtractionApplicationService.candidate/extract/extractFile；ingestion/ModelGateway.generate、InvoiceExtractionService | DocumentTaskService/Worker、web/DemoController/DemoApplicationService、相关配置、SecurityBoundaryTest |
| 统计缓存候选 | ParcelRelationImportService.detail；ParcelRelationRepository.storedTotals/totals/usedContracts | audit_run.statistics、parcel_input_revision.published_run_id；不要误把所有 detail 字段当不可变 |

## 2 开工实操
在真实仓库根目录记录 `git rev-parse HEAD`、`git status --short`、`git branch --show-current`、`git log -5 --oneline`、`java -version`、`./mvnw -v` 或 Windows `./mvnw.cmd -v`、Docker/Compose 版本、OS/CPU/RAM。核查 HEAD 和上传快照差异、原规范最新版；工作区脏时列出用户文件并保护，不能擅自 stash/reset。确保当前任务文件不与原升级状态冲突。记录源代码树 SHA、JAR SHA、实际 DB schema version、运行用户、关键配置（隐去密码）。

隔离环境必须使用唯一 Compose project、独立 volume、唯一数据库名/端口（不使用 8086/8087/默认用户 DB 55435；具体端口先查占用），所有测试连接回环。已有 `scripts/Start-R4Preview.ps1` / `r4-isolated.mjs` 有固定 r4 隔离标签/数据库/端口/JAR 校验；优先复用，若改为 upgrade 环境须建立等价隔离检查，不能删检查或伪造 state.json。测试报告可在 reports/tech-upgrade；临时文件 work/tech-upgrade。Compose 原 external volume `java-freight-audit_java-audit-db` 不得挂到试验环境。Testcontainers PG16 运行真实迁移，migration owner 与应用 runtime role 分离。

## 3 基线必须采集
- 离线 Maven 全量测试（读取实际 profile 与启用条件，命令参考 `./mvnw.cmd -B verify`；不擅自将 `-DskipTests` 用作验收）。记录每个类结果与跳过原因。真实 PostgreSQL 运行原 CaseWorkflowTest、ContractWorkflowTest、ContractRepositoryTest、TenantDatabaseTest、ReconciliationRunTest、SecurityBoundaryTest 等；任何关键用例跳过均不能作为通过。
- 固定合成数据：两企业+个人空间、每种角色、旧/新案件、未/已回款、冲销、多个合同版本/证据、跨日期和币种、至少一批 1200 票；记录 seed、输入 SHA、标准结果、样本来源。保留原 fixtures/r4。按真实 workflow 建案/发布，不能只插假 KPI。
- API 快照：原 GET /api/cases、/api/cases/{id}、/api/cases/eligible、/api/tariffs、/api/relations/{id}、runs/{run}；记录 HTTP code、JSON 键集合、空值/类型、排序、金额/时间格式、未知 ID 与越权响应、错误 body。正常用户及只读角色各采样；不用管理员替代。
- 旧版 SQL/结果基线：案件 list/detail（含旧案）/合同 list，执行计数、实际 `EXPLAIN (ANALYZE, BUFFERS)`（仅隔离库读查询）；记录总行数、金额摘要和固定输入、每轮延迟。后续分页实验不得与旧全量列表直接对比为优化收益。
- 复算基线：原同步提交 HTTP 延迟与完整批处理时间分开；记录导入扫描、入库、排队（旧无）、计算、发布与故障恢复；1200 与 10万票/10万收费行（如果环境可承受）分别采样。历史 113.8s/≤60s 保留，未跑原规模则写未验证。
- 原有普通账号浏览器 11 组入口从原 13 与脚本核实，运行真实 UI；至少案件、合同、调整、重复收费、关系、续算、告警、权限、文档回归均不得失去覆盖。原历史 LIVE 无授权未执行，IDEA GUI 外部阻塞，冻结 OCR 三份失败不改标准。

## 4 退出
填写 S00 报告、基线快照/哈希、原测试与跳过、历史未达项、当前工作区与分支策略。若原基线已经失败，区分预存失败和新失败；不能把预存安全缺陷当允许回归，关键业务失败必须记录并阻塞。计划入库 commit 可先做，仅含已核查规划文档，不宣称代码完成。S00 不改业务逻辑、不新增依赖、不新增迁移。
