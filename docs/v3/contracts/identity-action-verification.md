# Identity / ActionVerification 契约（AUTH）

关联决策：[ADR-002](../decisions/ADR-002-identity-transition.md)。状态：协议方向在 V3-01-C 冻结；**产品语义（撤权即时性、强制重登）未变更、未获用户新批准**。V3-01 只有同进程实现（`IdentityAccess` → `TenantAccess`）；远程实现从 02 起。

## 1. 目的与边界

- 给 document/audit/dispute 与页面入口提供：已验证 actor、稳定 space、组织角色、具体动作是否允许、撤权版本。
- 不提供：用户资料批量导出、密码、会话令牌、任意租户代办、业务资源授权（各服务仍需自己的资源范围判断）。
- 浏览器只把资源选择交给 facade；服务之间不传浏览器 Session/CSRF，也不信任请求头或消息字段中的 tenant。

## 2. 备选方案比较

| 方案 | 做法 | 结论 |
|---|---|---|
| A. facade 动作信封 + authority 每次复核（选定） | 单体 facade 验证 Session/CSRF/角色后，用带签名的短时动作信封调用 document；document 每次请求/领取/交付前向 authority 复核 actor/space/action | 与现状“每请求重查 + 事务内重验”一致；不扩散 Session；失联可关闭 |
| B. 把浏览器会话转发给 document，由 document 自查身份 | document 持有 Session/CSRF 并直连身份库或校验 cookie | 拒绝：扩散会话、跨服务 CSRF、拆库后仍直连身份表；违反“不让浏览器在四个服务间传播可信租户头” |
| C. 通用 OIDC/JWT 立即上线 | 引入身份提供方与令牌体系 | 本阶段不选：需用户批准的撤权/重登语义变化与部署范围；03 再核实实际组件版本 |

A 的代价：每次动作多一次内部验证与签名校验；收益是可关闭、无跨库查询、可逐点验收。

## 3. 请求/响应 schema（版本 1.0）

命令：`POST /internal/identity/verify`（03 起迁 identity；02 由单体 authority 提供）。

```json
{
  "schemaVersion": "1.0",
  "operationId": "9f0c…",
  "callerService": "document",
  "actor": "alice",
  "space": {"kind": "ORGANIZATION", "id": "org:7d2a…"},
  "organizationRole": "LOGISTICS",
  "action": "DOCUMENT_UPLOAD",
  "resource": {"type": "SOURCE_DOCUMENT", "id": null, "version": null},
  "requestDigest": "sha256:6b1e…",
  "issuedAt": "2026-12-26T06:10:00Z",
  "expiresAt": "2026-12-26T06:10:30Z",
  "nonce": "c1f3…",
  "signature": "hmac-sha256:5a9d…"
}
```

签名串：`callerService|operationId|actor|space.id|action|requestDigest|issuedAt|expiresAt|nonce`，HMAC-SHA256，密钥仅存运行环境（不写库、不入 Git、不打印）。时限 ≤ 30 s，允许 ±5 s 时钟偏差；nonce 在接收方 inbox 唯一保存 ≥ 10 分钟以拒绝重放。

响应：

```json
{
  "schemaVersion": "1.0",
  "operationId": "9f0c…",
  "decision": "ALLOW",
  "reasonCode": "",
  "actor": "alice",
  "space": {"kind": "ORGANIZATION", "id": "org:7d2a…"},
  "organizationRole": "LOGISTICS",
  "revocationEpoch": 42,
  "verifiedAt": "2026-12-26T06:10:00.120Z",
  "expiresAt": "2026-12-26T06:10:30Z"
}
```

`decision=DENY` 时 `reasonCode ∈ {ACCOUNT_DISABLED, MEMBERSHIP_REMOVED, ROLE_CHANGED, SPACE_MISMATCH, SESSION_INVALID, ACTION_NOT_ALLOWED, VERSION_CONFLICT}`，调用方不得回退到本地缓存授权。`revocationEpoch` 对该 actor 单调递增，禁用/改角色/移出组织/切空间/会话失效时增长；服务不得缓存超过当前请求。

## 4. 动作清单（与现有角色一致）

| action | 允许角色（现语义） | 使用点 |
|---|---|---|
| DOCUMENT_UPLOAD | OWNER/ADMIN/MANAGER/LOGISTICS | 上传受理 |
| DOCUMENT_STATUS / DOCUMENT_DOWNLOAD | 上传角色 + REVIEWER（下载按资源空间） | 状态、原件/页图下载 |
| DOCUMENT_CANCEL | OWNER/ADMIN/MANAGER/LOGISTICS | 取消任务 |
| DOCUMENT_PROCESS | OWNER/ADMIN/MANAGER/LOGISTICS | 后台领取/交接前按记录的上传者复核（02-B 新增，仅 document 调用） |
| DOCUMENT_EXTRACT | OWNER/ADMIN/MANAGER/LOGISTICS/REVIEWER | 同步文本/合同与旧账单提取（02-C 新增，仅 legacy-host 调用；配额仍在宿主唯一权威处扣减） |
| CANDIDATE_REVIEW | OWNER/ADMIN/MANAGER/LOGISTICS/REVIEWER | 候选明细/证据 |
| CONTRACT_DRAFT | OWNER/ADMIN/LOGISTICS | 候选→草稿 |
| CONTRACT_REVIEW | OWNER/ADMIN/REVIEWER | 字段复核/批准 |
| CONTRACT_PUBLISH | OWNER/ADMIN/MANAGER | 发布 |
| AUDIT_READ | 空间成员 | 结果/统计查询 |
| RECONCILIATION_SUBMIT | OWNER/ADMIN/LOGISTICS（BILL_CONFIRM 含 MANAGER，DUPLICATE_REVIEW 含 REVIEWER） | 复算提交/续算 |
| CASE_CREATE/SUBMIT | LOGISTICS/OWNER/ADMIN | 建案/送审 |
| CASE_APPROVE/RETURN/REGISTER/DECISION/CLOSE | REVIEWER/OWNER/ADMIN | 复核与登记 |
| CASE_PAYMENT/REVERSE | CASHIER/OWNER/ADMIN | 到账/冲正 |
| RECOVERY_READ | 空间成员（企业按角色） | 核销查询 |
| CASE_READ | 空间成员 | 案件列表/筛选/详情/可建案分页（05 新增） |
| CASE_UPDATE / CASE_REOPEN | LOGISTICS/OWNER/ADMIN | 改案/撤回批准（05 新增） |
| CASE_CANCEL | LOGISTICS/REVIEWER/OWNER/ADMIN | 取消未登记案件（05 新增） |
| RECOVERY_RETURN | REVIEWER/ADMIN | 兼容核销退回标记（05 新增） |
| REFUND_IMPORT | CASHIER/OWNER/ADMIN | 到账批量导入（05 新增） |
| LEGACY_CASE_OPEN / LEGACY_CASE_EDIT | ADMIN/OWNER/LOGISTICS/REVIEWER | LEGACY 建案与函件保存（05 新增） |
| LEGACY_CASE_SUBMIT | ADMIN/OWNER/REVIEWER | LEGACY 登记提交（05 新增） |
| LEGACY_CASE_READ | ADMIN/OWNER/LOGISTICS/REVIEWER | 函件下载（05 新增） |

动作只是入口条件；收费行身份、`difference`、金额上限、自审禁止、LEGACY 限制仍由业务服务本地守卫。
V3-05 的 CASE_READ/UPDATE/CANCEL/REOPEN 与 LEGACY 四类动作由 dispute 服务调用 identity 复核，角色语义与宿主原
`@PreAuthorize`/`requireRole` 一致（见 [V3-05-A 报告](../evidence/V3-05-A-report.md) §3.3）；`CASE_SUBMIT` 仍只
覆盖关系案件送审，LEGACY 登记使用 `LEGACY_CASE_SUBMIT`，因为宿主原来的提交角色范围更窄。

## 5. 校验时点（每点都必须可拒绝）

| 时点 | 校验内容 | 失败结果 |
|---|---|---|
| 上传受理 | actor/space/role + 当前动作 | 403/400，不落任务 |
| 页面/原件下载 | 当前 actor 对资源 space 的读取权与动作 | 403/404，不泄露存在性 |
| 后台领取任务 | 用记录的 created_by/role 重建上下文（每次领取） | 确认撤权 → `CANCELLED/AUTHORIZATION_REVOKED`；authority 不可达 → 不改变任务状态，租约到期后恢复 |
| 候选交接接收 | actor/space + 目标候选/任务版本 | 拒绝交接，不产生正式事实 |
| 人工确认 | 当前用户动作 + 候选/证据版本 | 403/409 |
| 合同发布、复算提交、建案/送审/回执/到账/冲正/结案 | 当前用户动作 + 资源版本 | 拒绝或 409 |

## 6. 撤权、竞态与失联

- 撤权语义不变：账号禁用、成员移除、角色变化、切企业、会话失效在**下一次校验点**生效；不因 token TTL 顺延，也不承诺比现状更弱的即时性。
- 在途解析：允许完成字节处理，但**交接与确认必须重新验证**；确认撤权则任务 `CANCELLED/AUTHORIZATION_REVOKED`，不产生候选。
- 失联关闭：authority 超时/不可达 → 用户动作 503 `IDENTITY_UNAVAILABLE`；后台暂停新领取；已领取任务不伪造成功，租约到期恢复。不得回退到 stale grants 或信任请求头。
- 并发：同一用户切空间/改角色与在途提交竞争，以 authority 返回的 `revocationEpoch` 与资源版本判定；不允许“检查后源事实已变”仍放行。

## 7. 故障与反例（02-B/03-A 必须实测）

| 反例 | 期望 |
|---|---|
| 撤权发生在解析中、交接前 | 交接拒绝；任务 CANCELLED；无候选/正式事实 |
| 角色变化后调用超权动作 | 403 `ROLE_CHANGED`；旧页面刷新后不可用 |
| 切企业后携带旧 space 的请求 | 403 `SPACE_MISMATCH`；不能跨空间读取原件 |
| 重放过期信封/改签名/换受众 | 401/403；nonce 冲突拒绝 |
| authority 宕机 | 用户动作 503；后台不新增领取；恢复后可继续，不重复扣模型额度 |
| 服务令牌伪造他租户 | 拒绝；服务令牌不携带用户授权 |
| 后台 token 长期有效 | 不存在：每次领取/交付都复核 |

## 8. V3-01 本地映射与 02/03 交接

- 本地：`IdentityAccess.current()` → `TenantAccess.current()`（`audit_identity_space`）；`backgroundActor()` → `TenantAccess.worker()`；每次数据库事务内仍由 `TenantTransactions` 调 `revalidate`。因此当前撤权语义与 00 基线一致（[B 报告](../evidence/V3-01-B-report.md) 有撤权重建反例）。
- 02：document 远程调用前，单体 authority 提供上述 verify；document 不持有身份库账号。
- 02-B 实现记录：`POST /internal/identity/verify` 由单体 `IdentityAuthority` 提供，接收 facade 的原始信封（含 `signature`），校验签名/时效/caller/动作后按 `app_user`+`membership` 当前状态裁决，并以 `identity_revocation_epoch`（V50）维护按 actor 单调的 `revocationEpoch`；授权指纹变化（角色/成员/停用/个人空间）时增长。`DOCUMENT_PROCESS` 只接受 `callerService=document`，用户动作只接受 `legacy-host`。document 在每次动作、每次领取与交接前调用；拒绝→403/409 且任务 `CANCELLED/AUTHORIZATION_REVOKED`，不可达→503 并暂停新领取。authority 不保存 nonce（重放由接收方 document 的 `identity_envelope_nonce` 拒绝）。
- 02-C 实现记录：新增 `DOCUMENT_EXTRACT`（同步文本/合同与旧账单提取），只接受 `callerService=legacy-host`；document 仍按信封中的 actor/space/role 向 authority 复核后才写入候选/提取事实。宿主在调用前完成现有 `@PreAuthorize` 角色检查并按用户动作扣减一次 `audit_quota_day`/共享计数，document 不持有配额表、不初始化 epoch（02-08 证据见 [C 报告](../evidence/V3-02-C-report.md)）。
- 03：同一契约迁 identity；旧 Session 转换与密码迁移另行核实，不改变角色政策。
- 未决（需用户批准才可变）：撤权即时性承诺、强制重登、维护窗口；本阶段均未改。
