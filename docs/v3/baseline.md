# V3 规划期源码核查基线

## 1. 核查性质

本文件是编写计划时的只读盘点，不替代 V3-00 的实测基线。核查分支 `main`，HEAD `1167ad08fe886e4fe53e71259d826781867c08b6`；初始 `git status --short` 为空，根 AGENTS.md/AGENT.md 与 HANDOFF.md 不存在，`docs/v3/` 是空目录。未启动应用、Docker、数据库或测试，未核实任何服务当前在线。后继 Agent 需重新确认 HEAD、工作区和运行资源。

旧文档已使用 V3-M0～M6 与 `reports/v3/`；这是历史第三阶段命名。本次固定 V3-00～06 与 `reports/v3-microservices/`。历史记录不改名、不覆盖。

## 2. 实际代码与迁移入口

以下源码路径相对 `src/main/java/com/example/freightaudit/`。表组来自现有迁移/调用链初步归类，**不是已迁移或完整授权表清单**；V3-00/01 要枚举所有表、视图、函数、触发器、FK、Batch 元数据及读写者。

| 业务 | 核实入口 | 当前耦合与迁移影响 |
|---|---|---|
| 身份 | `security/SecurityConfiguration.java`、`TenantAccess.java`、`TenantTransactions.java`、`OrganizationApplicationService.java` | Session/Basic；请求中读 app_user/membership，事务里通过 audit_identity_space 重验；后台从记录的发起人重建上下文。不是现成 OIDC/JWT 服务 |
| 原件 | `ingestion/SourceDocuments.java`、`web/SourceDocumentController.java` | source_document.content 及 extraction.raw_bytes/tariff_candidate.source_bytes 兼容读取；跨表回落，不能只复制 source_document 元数据 |
| 文档任务 | `contract/DocumentTaskService.java`、`DocumentTaskRepository.java`、`DocumentTaskWorker.java` | PG 持久任务；worker 依赖 ContractRepository、BillCandidateRepository 并在 tasks.finish 内创建候选；仅 web/all 角色运行，不是现成文档微服务 |
| 模型入口 | `contract/ContractExtractionApplicationService.java`、`ingestion/InvoiceExtractionService.java`、`ModelGateway.java`、`PrivacyMasker.java` | 同步提取和持久解析任务并存；AI 调用并非所有 PDF/OCR 任务必经。InvoiceExtractionService 还依赖 AuditStore，不能只搬 worker |
| XLSX/账单表 | `contract/TariffRateAttachmentService.java`、`ingestion/BillStatementImportService.java`、`BillStatementParser.java` | 文件解析、业务映射和正式事实须分开；附件原件/解析结果归 document，合同字段确认/发布归 audit |
| 核验 | `ingestion/ParcelRelationImportService.java`、`reconciliation/ParcelRelationRepository.java`、`ParcelAuditEngine.java`、`UpsAuditEngine.java` | 收费身份、输入、合同、调整、结果/发布、租约在当前同库事务闭包内 |
| 异步 | `ingestion/ReconciliationDispatchWorker.java`、`ReconciliationRabbitTransport.java`、`reconciliation/ReconciliationOutboxRepository.java` | 已有 db/rabbit 模式、Outbox、任务执行；`security/AuditRole.java` 区分 all/web/worker，独立进程仍共享代码与库 |
| 案件 | `dispute/CaseRepository.java` 的 create/submit/approve 等、`CaseApplicationService.java` | create 直接 JOIN audit_run/charge_assessment/charge_revision/charge_line，检查待调整并锁收费行；confirmedDifference 和 allocationLimit 保证跨批占用 |
| 核销 | `dispute/RecoveryRepository.java`、`RecoveryApplicationService.java`、CaseRepository 的 decision/payment/reverse/close | 新关系案件与 LEGACY 兼容路径并存；流水/回执/余额、案件状态和审计同库，不能漏迁旧案 |
| UI/查询 | `web/`、`src/main/resources/templates/`、`static/`、`mappers/` | Thymeleaf/Session，案件与合同 MyBatis 读模型和 JDBC 写模型共享租户事务；网关拆分不默认重写前端 |
| 配额/观测 | `security/SharedModelQuota.java`、`SharedQuotaStore.java`、`DemoQuota.java`、`AlertRepository.java` | Redis 共享模型配额+PG audit_quota_day；默认 local，无通用业务缓存。拆模型调用点不能重置每日额度或绕开旧计数 |

## 3. 技术与数据事实

实际 [POM](../../pom.xml)：Java 21、Spring Boot 4.1.3、Spring AI 2.0.3、MyBatis starter 4.1.0，JDBC/Batch/AMQP/Redis/Thymeleaf/Actuator/OTel。此处仅记录文件内容，不宣称重新解析依赖或验证官方兼容。服务化前核实所选适配组件与实际版本，不套用旧版教程。

`src/main/resources/db/migration/` 当前为 V1～V49。V11 原件引用 extraction/tariff_candidate；V12 输入/收费/应收/差额/占用；V19 confirmed_difference 引用 assessment；V20 文档任务/候选关联；V35～37 输入清单及源事实闭包；V38～48 异步调度/Outbox/恢复；V49 配额控制。跨服务拆库会影响 FK、函数、触发器及权限，迁表前必须建立替代规则。

单 Maven 应用，尚无四业务服务。`compose.s02-d.yml`/`compose.s03.yml` 已有隔离多角色与组件部署；它们不是本次 V3 拓扑。`.gitignore` 忽略 reports/、fixtures/、work/、target/、.github/ 等；当前本地有 fixtures 和 S04 证据目录，不代表陌生机器可复现。不得修改 ignore 以偷偷提交数据；V3 需另供 Git 内可发布的脱敏摘要与合成样本生成说明。

## 4. 已有证据与限制

历史来源：[S04 报告](../v2_plan/docs/tech-upgrade/handoff/S04-report.md)、[S04 交接](../v2_plan/docs/tech-upgrade/handoff/S04.md)、[V2 台账](../v2_plan/docs/tech-upgrade/08-ledger.md)、[原领域规格](../12-领域模型状态与业务不变量.md)。报告记录 162 tests/0F/0E/8S、14 组浏览器、多进程/MQ/配额故障、迁移与恢复等。这是历史构建的结果，本轮没有复跑、逐份核验 raw evidence 或将其迁为当前 PASS。

保留限制：R4-06-04 十万票/十万收费含库 113.8s 对 ≤60s 未达；S02 后不同场景还有更慢执行结果，不互相覆盖；冻结 OCR 三份整份全字段失败；S04 LIVE 未执行、IDEA GUI BLOCKED；单 broker 不代表高可用；无生产规模、承运商送达、真实退款或客户收益证据；缓存曾因收益不足 NOT_NEEDED。

## 5. V3-00 必须补齐

完整 API/页面与字段错误基线、全表/权限/依赖图、当前源码构建和测试分母、历史证据可用性、旧样本缺失时的处理、独立种子与对照、运行环境归属、性能阈值冻结与迁移恢复入口。未知项如实 UNKNOWN/BLOCKED，不根据本文件填入成功值。

## 6. 关键源码导航

- 文档原子边界：[DocumentTaskWorker](../../legacy-host/src/main/java/com/example/freightaudit/contract/DocumentTaskWorker.java)、[DocumentTaskRepository.finish](../../legacy-host/src/main/java/com/example/freightaudit/contract/DocumentTaskRepository.java)。后者仅包装现有本地事务；现有progress/ready等写入条件不等于可直接多实例安全运行，02必须建立旧执行者反例。
- 原件兼容回落：[SourceDocuments](../../legacy-host/src/main/java/com/example/freightaudit/ingestion/SourceDocuments.java)。
- 身份请求与事务：[SecurityConfiguration](../../legacy-host/src/main/java/com/example/freightaudit/security/SecurityConfiguration.java)、[TenantAccess](../../legacy-host/src/main/java/com/example/freightaudit/security/TenantAccess.java)、[TenantTransactions](../../legacy-host/src/main/java/com/example/freightaudit/security/TenantTransactions.java)。拆库后不能保留对身份表的跨库查询函数；各域用已验证上下文设置本地事务隔离，并按AUTH协议保持动作守卫。
- 同构建部署角色：[AuditRole](../../legacy-host/src/main/java/com/example/freightaudit/security/AuditRole.java)；核验持久化与执行：[ParcelRelationRepository](../../legacy-host/src/main/java/com/example/freightaudit/reconciliation/ParcelRelationRepository.java)、[ParcelRelationImportService](../../legacy-host/src/main/java/com/example/freightaudit/ingestion/ParcelRelationImportService.java)。
- 资金边界：[CaseRepository](../../legacy-host/src/main/java/com/example/freightaudit/dispute/CaseRepository.java)、[RecoveryRepository](../../legacy-host/src/main/java/com/example/freightaudit/dispute/RecoveryRepository.java)。
- 配额：[SharedModelQuota](../../legacy-host/src/main/java/com/example/freightaudit/security/SharedModelQuota.java)；最终历史报告：[S04-report](../v2_plan/docs/tech-upgrade/handoff/S04-report.md)。
