# Java 架构与数据设计

## 技术基线

建议 Java 21、Spring Boot 4.1.x 与 Spring AI 2.0.x 兼容组合。执行 M0 时核对 Maven Central 与官方兼容说明，选择正式发行补丁版本，用父 POM 和 BOM 锁定。选型依据为用户现有 Java 技能、原版能力和运行便利性。

| 职责 | 技术与理由 |
| --- | --- |
| 构建/接口 | Maven Wrapper、Spring MVC、Jakarta Validation。IDEA 可运行主类，API 可测试 |
| 持久化 | PostgreSQL、Spring JDBC、Flyway。保留数据库 SQL 能力，复杂费用算法在 Java 中明确表达 |
| 文件导入 | Commons CSV、Jackson、PDFBox。JSON/CSV 与文本 PDF 为初始范围；Excel/OCR 需按实际需求另行估算 |
| AI | Spring AI ChatClient、结构化输出、Bean Validation、有界重试。提取与函件各有场景、Prompt 版本和模型配置 |
| 脱敏 | 正则负责邮箱电话地址，本地 Java NER 负责人名。按 F02 做脱敏与运单保护对照；模型文件配置独立 |
| 批处理 | Spring Batch JDBC JobRepository、Spring Scheduler。检查点、任务状态、重试和手动触发共用任务实现 |
| 页面 | Thymeleaf、少量原生 JS、可本地加载的样式。单应用托管上传、看板、证据与复核页面 |
| 认证授权 | Spring Security Session、BCrypt、CSRF、方法/资源权限。审核人和只读用户有不同权限 |
| 观测 | Actuator、Micrometer、OpenTelemetry，Compose 可选 Prometheus/Grafana/Trace 接收端 |
| 验证 | JUnit 5、Spring Boot Test、Testcontainers PostgreSQL、固定模型响应和带条件的 LIVE 测试 |
| 部署 | Dockerfile、Compose app+postgres、可选 observability profile。挂载持久化数据和原文件 |

具体版本尚未锁定，实施时要验证依赖在同一组合内可用，避免照抄不同 Spring Boot 主版本的配置。初始交付一个可部署应用，包内职责明确。

## 正常数据流

```mermaid
flowchart TD
    U[财务或物流审核员] --> I[文本与PDF提取 / CSV与JSON导入]
    I --> R[(原文件与原始数据版本)]
    I --> A[脱敏 + 模型DTO + 原文金额回查]
    A --> V[算术与字段校验 / 人工确认]
    V --> R
    R --> J[Spring Batch 对账任务]
    C[(合同与费率版本)] --> J
    J --> P[计费重算 + 五类检查 + 金额归因]
    P --> Q[数据质量检查]
    Q --> S[承运商Z-score + 渠道分析]
    S --> O[(完整批次结果)]
    O --> W[看板 / 筛选 / CSV / 证据详情]
    W --> D[争议函草稿与人工编辑]
    D --> H[人工确认登记提交]
    H --> E[(审核事件与状态)]
    E --> W
```

失败时记录失败阶段和诊断。源数据或结果存在致命一致性问题时，本批结果不发布为成功。页面可以查看被隔离的数据和诊断，历史成功批次仍可查询。

## 包结构

一个 Maven 模块，包名可用 `com.example.freightaudit`。领域按 ingestion、contract、reconciliation、analytics、dispute、batch、security、web 组织，每个包内按需放 Controller、Service、Repository、DTO。关键类建议如下，最终命名以可读性为准。

- `InvoiceExtractionService` 协调脱敏、模型、票面金额回查和校验，返回提取版本与校验报告。
- `RateCalculator` 接收不可变运单、有效合同与规则集，返回计算明细。
- `ReconciliationService` 组织主账单选择、各类差异和归因。各规则返回证据与分项金额，最终归因阶段处理覆盖关系。
- `CarrierStatisticsService` 负责 Z-score、渠道分布和解释，不改变单票收费原始数据。
- `DisputeService` 根据某一结果版本组织证据、生成草稿、编辑与状态变更。
- `AuditJobConfiguration` 定义任务分步、重试和成功发布条件。定时器只触发作业。

不要新增通用规则 DSL、动态工作流平台或反射式 Agent 注册中心。需要拆分时按具体计算责任拆分。

## 数据模型

以下为逻辑分组，建表时可以合并简单配置表。每张表有明确主键、业务唯一键、时间和必要索引。

| 分组 | 主要数据 | 身份和关联 |
| --- | --- | --- |
| 导入与原件 | import_batch、source_document、extraction_run、validation_issue | 企业+来源+文件哈希查重；原件和提取结果版本分别保存 |
| 仓库记录 | shipment、measurement_record | 企业+承运商+运单号关联，测量修订记录来源与时间 |
| 账单 | carrier_invoice、invoice_line、accessorial_line | 来源渠道、原件、原行 ID、发票号均保留，invoice_line 不以运单号唯一 |
| 合同 | carrier_contract、rate_card_version、rate_tier、zone_mapping、fuel_index、service_commitment、accessorial_rule | 合同版本及业务生效区间，禁止相同匹配键有重叠生效配置 |
| 批次 | reconciliation_run、run_source、shipment_result、anomaly_result、quality_check_result | 每次 run 固定源批次、合同版本、规则版本、asOfDate 与代码版本 |
| 统计 | carrier_statistics、channel_statistics、flagged_exception | 关联 reconciliation_run 与运单结果，记录筛选原因 |
| 审核 | dispute_case、dispute_draft、dispute_event | case 绑定核验版本，事件追加保存，状态更新用版本校验 |
| 用户 | app_user、role、user_role、audit_event | 第一版单企业角色控制；如扩展多企业，资源访问统一加 enterpriseId |

查询索引至少覆盖承运商+运单号、合同匹配键+生效日期、runId+状态、runId+运单号、disputeCaseId+事件序号。数据库约束与应用校验配合处理重试和并发。

## 数量、金额与时间

1. 金额、重量、尺寸均显式携带单位；原输入值与标准化值分开。币种分组汇总，合同规则指定体积除数和进位阶梯。
2. 原版规则按英寸计算体积，体积重保留两位，取实重/体积重较大值后按整磅计费；最终以源码和边界测试确认。
3. 固定金额小数位、每一步舍入方式与比较容忍值。原版 Python round 和 PostgreSQL numeric 可能有半值差异，需要给出显式决定。
4. 原版费率匹配用扫描日期，小包样例用发货日期。`rateDateBasis` 与时区进入规则配置，不能依赖主机默认时区。
5. UI 索赔期限按 UTC 日重现，验证使用固定 Clock。生产扩展的时区规则由合同配置。
6. 金额差异、规则可申请金额、人工确认金额、承运商确认调账金额分别表达。初始项目能证明前两项和人工操作记录。

## 事务与恢复

- 模型提取耗时阶段与数据库事务分开。成功后用短事务写提取结果、校验报告和来源关联。
- 导入同一文件重复提交返回已有批次，不覆盖旧账单。不同文件中的相同运单按业务关联用于重复收费分析。人工确认两份文件为同一来源重复件时保存关联与排除理由。
- 批次分段处理，单票写入与检查点一致。恢复时同一 runId+shipmentId 唯一，避免双写。所有分段完成且质量通过后原子发布 run。
- 索赔登记采用 version 条件更新，重复操作返回已存在状态。重复请求不新增多条提交事件，冲突返回可诊断响应。
- 重算生成新结果版本。旧草稿仍绑定旧证据，新结果变更时提示审核人重新确认，防止旧金额提交到新结果。
- 演示初始化和性能造数有独立入口，导入正式数据前不得调用会清表的原版脚本。

## API 与页面

保留旧健康、文本提取和争议函接口的请求/响应适配层。新增上传、确认入库、合同导入、批次触发/进度、对账分页/详情、异常、统计、导出、草稿编辑和登记提交接口，路径在 M1 输出 OpenAPI 后固定。页面和接口共用应用服务及权限，生成函件或确认状态不能只在页面实现。

无模型密钥时禁用 AI 按钮并给出配置说明，确定性数据导入、对账、统计、证据和审核仍可使用。已有演示快照支持会话隔离，原数据的日期保持原样。

## 启动环境

新目录使用独立数据库，例如 `freight_audit_java`，端口由实际占用检查后确定。提供 `application-local.yml` 示例、`.env.example` 和 Maven Wrapper。正式密钥放 Git 忽略的本地配置或环境变量，配置样例不含可部署固定管理员密码。

IDEA 使用 Java 21 导入 pom，运行 Spring Boot 主类。Compose 首次启动由 Flyway 建表，样例初始化是显式 demo profile。两个路径使用同一套业务代码和数据库迁移。详细命令在实施完成后实际测试再写入 README。
