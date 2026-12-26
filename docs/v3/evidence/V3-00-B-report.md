# V3-00-B 报告：调用链、表权威草案与兼容矩阵

执行：2026-12-26，只读源码与迁移。原始提取：`work/v3-microservices/B/endpoints.txt`、`db-objects.txt`，归档 `reports/v3-microservices/V3-00/B/`。本报告是**静态核查**，动态响应、字节、RLS/FK 精确计数和浏览器行为由 C 批实测补齐；未补齐前 00-02/03 不标 PASS。

## 1. 入口规模

- `web/` 共 15 个控制器类（含 `ErrorAdvice`），**122 个方法级映射** + 4 个类级 `@RequestMapping` base。页面由 `WorkspaceController` 的 19 个路由 + `login/register/demo/error` 模板提供（Thymeleaf 7 个模板）。
- 结论：单应用内同时承载旧 UPS 路径（dataset/run/shipment）、中美小包路径（relations/charge）、合同、文档、案件、核销与告警；服务拆分必须按业务域重划，不能按控制器搬。

## 2. 关键调用链与事务边界（00-03 敏感跨域定位）

| 敏感点 | 实际调用链 | 事务/锁事实 |
|---|---|---|
| 文档候选原子事务 | [DocumentTaskWorker.execute](../../../legacy-host/src/main/java/com/example/freightaudit/contract/DocumentTaskWorker.java#L103-L185) 解析完成后在 `tasks.finish` 内创建候选并 `tasks.ready`；[DocumentTaskRepository.finish](../../../legacy-host/src/main/java/com/example/freightaudit/contract/DocumentTaskRepository.java#L184-L187) 仅包装 `transactions.write`；[ready](../../../legacy-host/src/main/java/com/example/freightaudit/contract/DocumentTaskRepository.java#L163-L169) 更新任务状态与 lease 清理 | 候选（`tariff_candidate`/`bill_candidate` + pages/blocks）与 `document_task` 状态在**同一租户事务**提交；解析在事务外；lease 清理与状态同写。多实例安全尚无独立反例（V3-02 建立） |
| 身份事务内重验 | [TenantTransactions.execute](../../../legacy-host/src/main/java/com/example/freightaudit/security/TenantTransactions.java#L40-L54) 每个事务先 `access.revalidate` 再 `set_config('audit.tenant'/'audit.actor')`；[TenantAccess.revalidate](../../../legacy-host/src/main/java/com/example/freightaudit/security/TenantAccess.java#L22-L28) 调 `audit_identity_space`；[requireReconciliation](../../../legacy-host/src/main/java/com/example/freightaudit/security/TenantAccess.java#L30-L38) 追加动作级复核 | 身份表（`app_user`/`membership`/`organization`）与业务表**同库同事务**；撤权/切换组织在事务开始即失败。拆库后该函数不能跨库保留（AUTH OPEN） |
| 案件收费行锁/待调整守卫/金额占用 | [CaseRepository.create](../../../legacy-host/src/main/java/com/example/freightaudit/dispute/CaseRepository.java#L112-L163)：JOIN `charge_assessment`+`audit_run`+`charge_revision`+`charge_line`+`parcel_shipment` → `lockLine`(L143) → `requireNoPendingAdjustment`(L144) → `confirmedDifference`(L145) → `allocationLimit`(L147) → 插入 `dispute_case`+`case_allocation` | 同事务内跨 audit/dispute 表读取并锁收费行；`case_allocation` 按差额占用金额；[submit](../../../legacy-host/src/main/java/com/example/freightaudit/dispute/CaseRepository.java#L196-L222) 再次校验待调整与分配金额一致；[reversal](../../../legacy-host/src/main/java/com/example/freightaudit/dispute/CaseRepository.java#L415-L438) `for update` 锁到账流水 |
| V35 输入闭包/源事实互斥/租约 | [ParcelRelationImportService.confirm](../../../legacy-host/src/main/java/com/example/freightaudit/ingestion/ParcelRelationImportService.java#L145-L188) 在同一写事务内建 dataset/来源原件/输入/批次并 `freezeAndDispatch`；[prepareRun](../../../legacy-host/src/main/java/com/example/freightaudit/ingestion/ParcelRelationImportService.java#L201-L219) 冻结 input/contract/implementation 摘要；[executeRun](../../../legacy-host/src/main/java/com/example/freightaudit/ingestion/ParcelRelationImportService.java#L234-L262) 先 `requireReconciliation` 再 `claim` 取得 token/manifestDigest，块内 `requireExecution`(L350-L355) 校验租约与摘要 | `reconciliation_resource_lock`（V35 强制 RLS）与块内检查点同事务；`reconciliation_source_*` 触发函数（V35 循环建 3 触发器×源表）阻止已冻结源被改；`reconciliation_dispatch/outbox` 同库持久化任务 |
| 复算发布/租约 | [ReconciliationOutboxRepository](../../../legacy-host/src/main/java/com/example/freightaudit/reconciliation/ReconciliationOutboxRepository.java#L14-L53) 用 `audit_claim_reconciliation_outbox`、`audit_message_dispatch`、`audit_reconcile_reconciliation_outbox` 函数 | 发布意图、消息状态与批次状态同库；异步最终一致性不承担金额唯一性 |
| 原件字节跨表回落 | [SourceDocuments.copyTo](../../../legacy-host/src/main/java/com/example/freightaudit/ingestion/SourceDocuments.java#L30-L36) `coalesce(d.content,e.raw_bytes,c.source_bytes)` | 原件不只在 `source_document.content`；拆文档库必须连同 extraction/tariff_candidate 的字节一起迁移，不能只复制元数据 |

权限入口：Spring Security Session + HTTP Basic，`/health`、`/actuator/health`、静态资源、`/login`、`/register` 匿名；`/admin/**`、`/actuator/**` 仅 ADMIN；其余任意角色。[SecurityConfiguration](../../../legacy-host/src/main/java/com/example/freightaudit/security/SecurityConfiguration.java#L55-L94) 每请求重查 `app_user.enabled` 与当前组织 membership，失配即 403 并使会话失效。方法级 `@PreAuthorize` 分布在合同发布/送审/案件/核销/关系输入（共 40+ 处）。

## 3. API 兼容矩阵（00-02）

错误语义统一由 [ErrorAdvice](../../../legacy-host/src/main/java/com/example/freightaudit/web/ErrorAdvice.java#L22-L43)：400 输入/业务校验、403 权限、404 记录不存在、409 并发版本冲突与 P0206/P0207 源事实冲突、413 上传超限、503 服务未就绪；`Accept: text/html` 时返回中文 HTML 错误页。金额字段为 `BigDecimal`，币种仅 `CNY`/`USD`，新关系案件限 CNY。

| 业务路径 | 端点组 | 角色/授权 | 成功语义 | 失败与拒绝 | 动态证据位（C 批） |
|---|---|---|---|---|---|
| 注册/登录/会话 | `POST /register`、`GET /login`、`GET /api/session`、`GET /health` | 匿名/已登录 | 302 登录页、JSON session+csrf、health 200 | 重名/弱口令 400；未登录 302；停用 403 | C-browser：注册→登录→中文失败提示 |
| 组织/工作空间 | `/api/organizations`（list/create/switch/invite/join/remove）、`/api/workspace`、`/post /admin/user`、`/schedule`、`/carriers` | MANAGER/ADMIN 视动作 | 组织切换后隔离可见 | 非成员 403、跨租户 0 行、邀请失效 400 | C-browser：建组织/切换/隔离 |
| 合同与费率 | `POST/GET /api/tariffs`、`/search`、`/{id}/revisions|submit|approve|return|publish|withdraw`、`/evidence`、`/attachments(+rows|mapping|source)` | 录入 OWNER/ADMIN/LOGISTICS；复核 OWNER/ADMIN/REVIEWER；发布 OWNER/ADMIN/MANAGER | 版本/状态机、附件行/映射、证据 | 越权 403、非法状态 400、并发 409 | C-browser：上传→送审→退回→复核→发布→附件 |
| 文档与候选人 | `/api/documents`、`/{id}/source`、`/api/tariffs/uploads(+cancel)`、`/candidates/{id}/source|blocks|pages|image`、`/api/relations/bills/uploads|statements`、`/bills/{id}/lines|confirm|source` | 任意登录角色（上传动作由服务校验） | 202 任务受理、原件字节可下载 | 413 超限、400 类型/解析失败、403 下载越权 | C-browser：PDF/DOCX/XLSX/图片上传、下载字节一致 |
| 输入/复算（中美小包） | `/api/relations`、`/contracts`、`/preview`、`/import`、`/{id}`、`/adjustments/{id}/confirm|reject`、`/duplicates/{revision}/review`、`/{id}/recalculate`、`/runs/{run}(+resume|cancel)` | OWNER/ADMIN/LOGISTICS；重复复核含 REVIEWER | preview 返回确认 hash；import 202/重复 200；run QUEUED→COMPLETED | hash 不一致 400、源事实冲突 409、无权 403、已结束 400 | C-browser+API：预览→确认→复算→取消/续算 |
| 旧 UPS 路径（兼容） | `/datasets/import|sample|csv`、`/runs`、`/runs/{id}/restart`、`/api/results/{run}(+/page)`、`/api/runs`、`/api/datasets`、`/api/queue/*`、`/export/{run}`、`/bulk/{run}`、`/shipments/{run}/{tracking}`、`/extract*`、`/api/generate-dispute`、`/cases/open|draft|generate|submit|download` | 导入/重跑 OWNER/ADMIN/LOGISTICS；批量 OWNER/ADMIN/REVIEWER | 旧数组形状与分页保持 | 400/403/404/409 同上 | C-browser：旧路径导入/结果/导出/旧案 |
| 案件（RELATION+LEGACY） | `/api/cases`、`/search`、`/eligible`、`/{id}`、`POST`、`/update|submit|return|approve|reopen|register|cancel|decision|payments|reversals|close` | 建/改/送审 LOGISTICS/OWNER/ADMIN；复核 REVIEWER/ADMIN；分权自审拒绝 | 版本号递增、状态机、占用/登记/到账/冲正/结案 | 版本冲突 409、自审/越权 403、金额超限 400、LEGACY 兼容 | C-browser：建案→送审→复核→回执→回款→冲正→结案 |
| 核销/回款 | `/api/recovery`、`/template`、`/{id}/payments/import`、`/{id}/return|decision|payment` | 到账 OWNER/CASHIER/ADMIN；复核 REVIEWER/ADMIN | CSV 200 条上限整批入账、余额视图 | 表头/金额错误 400 整批未入账、重复到账 409 | C-browser：模板→导入→余额 |
| 告警/追踪/监控 | `/api/alerts`、`/{id}/ack|resolve`、`/api/traces`、`/actuator/health|prometheus` | ADMIN（actuator）/任意角色（告警） | 告警状态机、指标族 | 404/403 | C：/health、指标存在性 |

说明：本矩阵给的是**现状契约**（路径/角色/状态码/金额语义）。字段级 null/排序/分页/下载字节的实测快照在 C 批生成 `api/` 证据；未测项不视为兼容已证明。

## 4. 表权威草案（00-03）

单库 `public` schema，51 个 `create table`、46 个函数、40 个触发器、1 个视图（`recovery_balance`）、74 处 `references`。RLS 通过 V9/V12 的 `DO ... foreach` 循环（12+13 张表）与显式语句建立，策略名多为 `tenant_boundary`；身份/目录/告警表按设计例外。**精确表/策略/FK 计数与 runtime 角色读写权限以 C 批 fresh DB 的系统目录查询为准**。

| 目标归属（草案） | 主要表 | 说明/风险 |
|---|---|---|
| identity | `app_user`、`organization`、`membership`、`invitation`；函数 `audit_login`、`audit_identity_space`、`audit_member_role`、`audit_register_account`、`audit_account_invitable`、`audit_initial_manager`、`audit_sync_directory`、`audit_platform_admin`、`audit_parent_tenant` | 当前被所有业务事务跨域调用（`audit_identity_space`），拆库前必须替换为受信上下文（AUTH OPEN） |
| document | `source_document`、`extraction`、`document_task`、`document_task_image`、`document_task_directory`、`tariff_candidate`、`tariff_candidate_page`、`tariff_candidate_block`、`tariff_field_review`、`tariff_rate_attachment`、`tariff_rate_mapping`、`tariff_rate_row`、`bill_candidate`、`bill_candidate_line` | 原件字节分散在 `source_document.content`/`extraction.raw_bytes`/`tariff_candidate.source_bytes`；候选与任务同事务（见 §2） |
| audit（核验/计价/正式事实） | `carrier`、`tariff_version`、`carrier_statement`、`carrier_decision`、`parcel_input_revision`、`parcel_shipment`、`parcel_shipment_revision`、`input_charge`、`charge_line`、`charge_revision`、`expected_charge`、`charge_adjustment`、`charge_duplicate_review`、`audit_run`、`audit_run_directory`、`audit_schedule_directory`、`shipment_result`、`charge_assessment`、`charge_finding`、`dataset`、`audit_event`、`audit_alert`、`audit_quota_day`、`reconciliation_dispatch`、`reconciliation_dispatch_capacity`、`reconciliation_outbox`、`reconciliation_resource_lock` | 复算闭包/租约/发布/指标均在此域；`dispute_case` 通过 JOIN/锁读这些表（FIN OPEN） |
| dispute | `dispute_case`、`case_allocation`、`confirmed_difference`、`claim_registration`、`refund_entry`、`legacy_case_mapping`、视图 `recovery_balance` | `confirmed_difference` 与 `case_allocation` 是金额占用权威；`legacy_case_mapping` 保 LEGACY 兼容 |

跨域依赖（必须在拆分前建立替代规则，不能只删 FK）：

1. dispute → audit：`dispute_case.run_id`、`case_allocation.difference_id`、`confirmed_difference.charge_line_id`、`charge_assessment`；`CaseRepository.create` 在事务内 JOIN 并锁 `charge_line`。
2. document → audit：候选（`tariff_candidate`/`bill_candidate`）被合同确认/账单确认读取；候选创建依赖 `ContractRepository`/`BillCandidateRepository` 与租户上下文。
3. audit → document：复算读取原件字节（`source_document` 及回落后备列）与合同附件行。
4. identity → 全部：`audit_identity_space` 在每个事务内被调用；`app_user`/`membership` 被每请求过滤器读取。
5. dispute/audit → audit_event/audit_alert：状态变更与告警同事务写入。

## 5. 数据库对象清单（静态）

- 表 51、函数 46、触发器 40、视图 1、显式 `create policy` 33 处（含 3 个动态循环创建点）、`references` 74 处。完整名单见 `db-objects.txt` 归档。
- 重要函数：`audit_identity_space`（授权）、`audit_register_account`/`audit_login`（账号）、`audit_claim_reconciliation_dispatch(_for)`/`audit_claim_reconciliation_outbox`/`audit_message_dispatch`/`audit_reconcile_reconciliation_outbox`（租约/发布）、`audit_reconciliation_manifest(_guard)`/`audit_reconciliation_source_resources`/`audit_reject_source_mutation`（V35 闭包）、`audit_assert_reconciliation_writable`、`audit_run_terminal_guard`、`audit_document_queue`/`audit_recover_document_tasks`、`audit_quota_day` 相关。
- 触发器族：不可变事实（`*_immutable`）、源事实守卫（`reconciliation_source_insert/update/delete`，V35 循环对 20+ 源表建触发器）、候选守卫（`candidate_*`）、目录同步（`dataset_directory`/`run_directory`/`document_task_directory_sync`）、租户一致性（`audit_run_tenant`/`shipment_result_tenant`/`dispute_case_tenant`）。
- 迁移版本 V1～V49；本轮未新增、未修改。

## 6. 与规划期 baseline 的差异/待核

- 规划期称“V11 原件引用 extraction/tariff_candidate”，本轮确认 [SourceDocuments](../../../legacy-host/src/main/java/com/example/freightaudit/ingestion/SourceDocuments.java#L30-L36) 仍按 `coalesce` 回落，一致。
- 规划期未给出表/策略精确计数；本轮静态统计与 S04 历史报告（50 张含 space 表、56 策略、62 复合 FK）**口径不同**（历史含 Flyway/Batch 元数据与动态对象），须在 C 批以 fresh DB 系统目录重新统计后统一口径，不能直接引用历史数字。
- 未发现需要修改业务源码的静态缺陷；动态行为、错误码与并发反例在 C 批验证。
