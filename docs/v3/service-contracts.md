# V3 服务契约通则与最小契约目录

本文件定义设计规范及实现时必须补齐的契约；不是已上线 API。V3-00 冻结现有外部接口，V3-01 将内部契约细化成逐字段 schema、示例和契约测试索引。具体新 URI、组件与事件 schema 未核实前不伪造为已实现。

## 1. 通用请求与响应

- 内部命令包含 operationId/idempotencyKey、经验证的 actor/space、资源 ID/版本、correlationId、payload schemaVersion；服务身份与用户授权分别校验。space 只用于定位，不能自证授权。
- 幂等范围为 tenant+业务动作+调用方+key；服务端保存规范化请求摘要、状态、原响应/结果引用。相同 key 同内容返回同业务结果，不同内容返回冲突；超时用原 key 查状态/重试，不换 key 再扣费/占款。并发首次请求用数据库唯一性收敛，保留时长覆盖业务重放窗口并在具体契约冻结。
- 金额用十进制字符串+currency，单位/日期/时区/可空值显式；不通过 JSON number/double 改变精度。列表保留稳定排序和筛选/分页快照口径。
- 新内部错误使用稳定 code、中文 message、correlationId、可重试标记；区分无身份/越权/资源不存在/版本或业务冲突/校验失败/依赖不可用。外部兼容层保留原 HTTP 状态和 body，不能把所有错误统一为 200/500 或泄漏对象存在性。
- 每次外呼有连接/响应/总时限和有界重试；数据库写事务不包住模型/OCR/不受控远程等待。跨服务协议若需短期授权/源保护，必须定义有效期、故障关闭、完成与回收，不以泛用重试保证正确。

## 2. 身份与动作授权契约

authority 提供已验证 actor、个人/企业空间、组织角色、具体请求动作的有效性和撤权/版本上下文。account disabled、membership removed/role changed、切企业、会话失效、撤销中的任务要有确定结果。服务令牌不得赋予任意租户代办权。

02 阶段 authority 在单体，仅暴露最小验证功能；03 阶段 authority 在 identity。禁止 document 共享原登录库账号。用户 header、X-Forwarded-For、消息字段和自签“内部可信”对象都不是身份依据。桥接具体机制、校验时点及撤权一致性是 [AUTH ADR](decisions/ADR-002-identity-transition.md) 硬门，不能用本段名词替代协议。

## 3. 跨域契约目录

| 契约 | Owner → Consumer | 必须携带/保证 | 阶段 |
|---|---|---|---|
| Identity/ActionVerification | authority → document/audit/dispute/入口 | actor、稳定space、动作、资源范围、有效性/撤权版本；最小信息，不回传密码 | 01设计/02过渡/03切换 |
| DocumentReceipt/TaskStatus/Cancel | document → 页面/facade | 原件ID、解析任务ID、真实状态/诊断/版本；取消与完成竞态可解释 | 02 |
| EvidenceRead | document → 经授权的页面/业务服务 | 同租户文档、版本、SHA、页/段/单元格、原件字节；下载时授权，不返回任意文件路径 | 02 |
| ExtractionResult + ReviewImport | document → audit或过渡宿主 | 不可变 extractionId/version、输入SHA、schema/parser/model版本、候选/验证/证据引用、发起者、幂等键；只生成审核候选 | 02 |
| ConfirmCandidate | 浏览器/facade → audit宿主 | 确切 extractionVersion、人工修订/证据确认、业务版本/权限；本地事务产出正式事实 | 02/04 |
| AuditRunSubmit/Status/Cancel/Resume | audit → 页面/worker | input/contract/implementation摘要、requestKind、任务ID、终态/进度；旧字段兼容 | 04 |
| PublishedAssessmentSnapshot | audit → dispute宿主 | publishedRun、assessment、稳定chargeLine/obligation、币种/金额/资格、源修订、证据摘要；只读投影不是额度 | 04/05 |
| ClaimAdmission/SourceMutationGuard | audit ↔ dispute宿主 | 授权/稳定身份/来源版本/操作键、串行化或保护凭证、状态查询/恢复；并发调整不可绕过 | 04设计落实/05迁移 |
| DisputeCommand/SettlementQuery | dispute → 页面/聚合 | 案件版本、预期状态、具体动作、allocation/entry引用；本地金额/审计原子 | 05 |

正式接口资产在各阶段实现时放 `docs/v3/contracts/` 下的版本化说明/Schema/OpenAPI/AsyncAPI（按实际工具选择），同时记录 producer/consumer、兼容窗口和测试。当前不创建伪实现协议文件；契约冻结是 01/各阶段分析批次的交付。

## 4. 事件与任务分开

事件描述已提交事实，例如 ExtractionReady、AuditResultPublished、CaseRegistered；任务通知只唤醒从数据库领取工作。事件 envelope 至少含 eventId、eventType、schemaVersion、producer、occurredAt、aggregateId/version、space、correlation/causationId、payload/reference。消息 space 必须与受信事件源、资源归属校验，消费者不把它当用户授权。

本地业务写入+outbox 同事务；发送 confirm/return 与落账有界重试；消费者 inbox(eventId)+本地业务结果同事务，成功后 ack。乱序按 aggregate/version 检测，不覆盖新版本；缺失可经 owner 查询补齐。未知 schema/恶意事件进入可诊断隔离/死信，重放需审批范围及审计，不盲目无限重试。

原件、完整合同、模型原文、密码/会话/密钥不进 MQ。引用式载荷需 owner 受控读取、大小限制及摘要校验。MQ 至少一次不等于业务 exactly-once，不宣称单 broker 高可用。

## 5. 兼容与演进

新旧服务版本兼容窗口在首次部署前冻结，至少测试 producer N/consumer N-1 和反向允许组合，字段新增/删除/枚举变化都有策略。破坏性变更先提供兼容适配和消费者迁移，再退役；不能同日强制全部升级冒充独立部署。

保留旧公开 URL、金额/null/错误、候选ID/原件ID映射及浏览器重登路径。事件 schema 和 API 文档只能说明规格，实际契约测试、数据库与浏览器证据必须对应真实构建。
