# V3 架构与服务所有权

## 1. 现状、目标及命名

当前是单 Maven/Spring Boot 应用，已有 all/web/worker 角色及异步复算，不是四个业务微服务；具体入口见 [baseline](baseline.md)。目标四服务独立构建、独立写库、独立迁移、明确 API/事件；可共仓开发，不要求四个 Git 仓库或四台数据库服务器。

```mermaid
flowchart TB
  Browser[浏览器/API] --> Edge[统一访问入口/页面聚合]
  Edge --> Identity[identity 身份与组织]
  Edge --> Document[document 文档接入与提取]
  Edge --> Audit[audit 运费核验]
  Edge --> Dispute[dispute 争议与追偿]
  Document --> DocWorker[document worker: 解析/OCR/模型]
  Audit --> AuditWorker[audit worker: 复算/恢复]
  DocWorker --> Model[外部模型: 仅显式授权]
  Document <--> MQ[RabbitMQ: 任务通知/业务事件]
  Audit <--> MQ
  Dispute <--> MQ
  Identity --> Idb[(identity DB)]
  Document --> Ddb[(document DB: 含原件)]
  Audit --> Adb[(audit DB)]
  Dispute --> Cdb[(dispute DB)]
```

图是目标而非当前实现。身份验证适用于所有服务，图省略连线；MQ 不取代同步读取与重要命令响应。Redis 仍仅承担已有共享模型额度，按最终调用点确定唯一计数权威；无需另建 quota 服务。

## 2. 数据所有权

| 服务 | 最终权威 | 明确不拥有 |
|---|---|---|
| identity | app_user、个人空间目录、企业、membership、邀请及身份/撤权状态 | 每个服务的具体资源授权和业务状态机 |
| document | source_document、原件内容、页图/段落/表格解析、document_task、提取尝试与原始候选、解析/模型版本、证据定位 | 正式合同/费率发布、收费确认、案件认可与退款 |
| audit | 正式合同版本和已复核参数、正式账单/交运/收费修订/调整、应收、assessment/finding、输入闭包、run/checkpoint/Outbox、已发布统计 | 索赔占用与到账核销的第二份可写权威 |
| dispute | confirmed_difference 确认金额账本、case_allocation、案件/批准修订、回执、退款/冲正、核销/LEGACY映射 | 合同计价、原始收费修订与正式复算 |
| 各服务本地 | 本域 audit_event、告警、inbox/outbox、技术迁移历史 | 其他服务的业务表、密码副本或可写共享实体 |

表名是现有概念映射，不能机械复制整表。tariff_candidate/extraction 混有原始提取与业务审核字段，V3-01 必须按列和调用拆分：document 保存原始候选；audit 保存本地人工复核与确认记录，并引用不可变 extractionVersion/evidence。用户确认和合同发布仍只在 audit。

每个服务内保留租户复合关联与 RLS。跨库用受控引用/本地只读投影/摘要验证替代 FK；必须证明租户、版本、来源存在和删除保护，不允许“拆库所以不再校验”。identity 的个人空间标识和现有 actor 标识保持稳定或具有不可漂移映射。

## 3. 关键协作

### 文档到正式事实

接收原件与持久任务 → 受限解析/提取 → document 保存候选和本地事件 → audit 幂等接收审核候选 → 用户对照证据确认 → audit 写正式事实/合同审核发布。消息完成不表示人工确认，也不自动触发正式入批。

现有 tasks.finish 的原子范围拆开后，任务 READY 与下游候选可见之间可能有空档。为交接维护 PENDING/DELIVERED/FAILED 等技术状态和幂等映射，不覆盖现有解析状态；兼容 URL 只能在映射存在后指向可读页面，不能返回虚构 candidateId。下游中断不重做已成功提取或重复扣模型额度。

### 核验到争议

audit 发布不可变结果版本，提供收费稳定身份、资格、币种、计算与证据快照。dispute 只接受经授权且版本有效的来源，在本地串行化确认差额/占用与案件创建。核验输入/调整变化与案件 create/submit 等跨服务守卫必须通过 [FIN 决策](decisions/ADR-003-financial-boundary.md) 保持串行语义。结果事件投影可用于列表，不能单独作为索赔准入。

### 身份与组织

首次拆 document 时 authority 暂在单体；文档身份适配器只通过有认证的内部接口重验用户/空间/动作，不直连 app_user。V3-03 将同一 authority 契约移到 identity。服务身份仅允许调用契约，不天然拥有用户资料或操作权限。

浏览器先保留 Session/CSRF、中文 Thymeleaf 和兼容 URL。访问入口代理/组合页面，不替业务服务批准操作；不让浏览器在四个服务间自行传播可信租户头。长期 OIDC/Session 组合的具体组件与撤权模型在 AUTH ADR 决定，不自行造协议或把 token 到期当即时撤权。

## 4. 过渡宿主和删除清单

| 结束阶段 | 新服务 | 暂留单体职责 | 必须关闭/收口 |
|---|---|---|---|
| V3-01 | 无 | 全业务，边界适配在同进程 | 无新增远程依赖 |
| V3-02 | document | 身份/组织、正式事实、核验、案件、页面 facade | 原本地解析/提取权威写者停用；保留只读历史读取至核对完成 |
| V3-03 | identity + document | 核验/案件和页面 | 原身份/成员写路径停用；旧会话转换和角色映射完成 |
| V3-04 | 加 audit | 案件/核销及兼容页面 | 原核验/输入写者与调度停用；资金桥有明确 owner |
| V3-05 | 加 dispute | 只允许无领域写入的路由/页面壳 | 案件/核销旧写者停用，过渡身份/资金适配器移除或收为正式契约 |

只有在实际流量、权限、调度和迁移验证后才算停用，不以删 Controller 证明。旧数据库只读保留范围/期限由迁移报告确定，不自动删除。

## 5. 构建、运行与基础设施

目标可采用 Maven 多模块：identity-service、document-service、audit-service、dispute-service、gateway/页面宿主、仅技术性的 platform-support；具体目录在 V3-01 冻结，V3-02 起按真实需求创建模块。共享包不得包含服务 Repository、领域可写实体、全量数据库权限或业务状态机。边界契约允许独立发布/兼容，不要求所有服务同版部署。

同一个 document 或 audit 构建可区分 api/worker；API 与 worker 只访问本域库。本地一个 PG 实例可承载独立数据库和账号，不能共用超级权限。各服务迁移步骤与 runtime 分离，保留 RuntimeDatabaseGuard 等效检查。

Compose 服务名可用于本地发现；访问入口的实现需与当前 Boot/Servlet 页面适配，无理由不加注册中心、配置中心、服务网格。默认 PG 原件，若拟引入对象存储须先证明需要并解决二进制/元数据双写、授权、孤儿清理及备份恢复。

## 6. 观测及失败边界

贯穿 request/correlation、document/task、input/run、assessment、case/entry 引用；业务标识用于受控日志/追踪，不用租户/用户/文档 ID 做指标标签。每个服务记录本域事实与审计同事务，跨服务聚合仅是可重建视图。

document/模型故障不得阻塞已有结果查询、人工核验和核销；MQ 故障可积压已持久意图，但不能伪造完成；identity 不可验证时相关操作拒绝，不能降级为信任头；Redis shared 故障按原规则拒绝模型调用；dispute 不可确认资金状态时拒绝相关资金敏感变更，不能用 stale cache 放行。
