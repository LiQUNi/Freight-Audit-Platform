# Identity 目录、认证与浏览器会话契约（V3-03 冻结）

关联决策：[ADR-002 §V3-03-A](../decisions/ADR-002-identity-transition.md)。状态：V3-03-A 设计冻结；实现与运行证据在 03-B/C/D 产出。协议字段与 [Identity/ActionVerification](identity-action-verification.md) 1.0 并存，后者不改。

## 1. 边界

- identity 是账号、企业、成员、邀请与撤权序号的**唯一可写权威**；宿主与业务服务不得直连其库或保留可写身份实体。
- identity 不签发浏览器令牌、不持有浏览器 Session；浏览器 Session/CSRF/Basic 仍由访问入口（过渡期为宿主进程，03-C 起可经 access 入口转发）提供。
- 本契约只承担身份与目录；业务资源授权、角色分工、禁止自审、金额/资格仍由各业务服务本地判断。

## 2. 内部调用通用规则

| 项 | 规则 |
|---|---|
| 传输 | 仅内部受控网络/本机回环；生产必须 TLS；不写日志请求体；密码不落库、不入 Git、不打印 |
| 服务身份 | 每个请求带 `schemaVersion=1.0`、`operationId`、`callerService`、`issuedAt`/`expiresAt`（≤30 s）、`nonce`、`signature`（HMAC-SHA256，签名串 `callerService|operationId|actor|spaceId|action|requestDigest|issuedAt|expiresAt|nonce`） |
| 受众 | `callerService ∈ {legacy-host, document, audit, dispute, gateway}`；未知调用方 403 |
| 幂等 | 写操作带 `idempotencyKey`；同 key 同内容返回同结果，不同内容 409 `DUPLICATE_REQUEST` |
| 错误 | 稳定 `code` + 中文 `message`；`UNAUTHENTICATED`(401)、`ACTION_REVOKED`(403)、`SPACE_MISMATCH`(409)、`ROLE_CHANGED`(409)、`VALIDATION_FAILED`(400)、`DUPLICATE_REQUEST`(409)、`IDENTITY_UNAVAILABLE`(503) |
| 超时 | 宿主/业务服务调用 identity 的连接/响应/总时限 ≤3 s，失败即关闭（503），不重试成“放行” |

## 3. 端点（schema 1.0）

### 3.1 `POST /internal/identity/verify`

字段、签名、动作清单、撤权与失联语义完全沿用 [Identity/ActionVerification](identity-action-verification.md) §3～§7；03 起由 identity 服务提供，02 的宿主 authority 退役为兼容代理。响应新增可选字段 `platformRole`（`ADMIN/REVIEWER/VIEWER/OWNER`，仅用于平台管理动作判定），旧消费者忽略未知字段。

### 3.2 `POST /internal/identity/authenticate`

浏览器登录委托；只在宿主→identity 内部使用。

```json
{
  "schemaVersion": "1.0",
  "operationId": "…",
  "callerService": "legacy-host",
  "username": "alice",
  "password": "<明文，仅本请求内使用，不记录>",
  "issuedAt": "…",
  "expiresAt": "…",
  "nonce": "…",
  "signature": "hmac-sha256:…"
}
```

响应：

```json
{
  "schemaVersion": "1.0",
  "operationId": "…",
  "decision": "ALLOW",
  "reasonCode": "",
  "actor": "alice",
  "platformRole": "OWNER",
  "enabled": true,
  "spaces": [{"kind": "PERSONAL", "id": "user:alice", "role": null},
             {"kind": "ORGANIZATION", "id": "org:…", "role": "MANAGER"}]
}
```

- 失败：`decision=DENY`，`reasonCode ∈ {ACCOUNT_DISABLED, BAD_CREDENTIALS, UNAUTHENTICATED}`；宿主映射为原有登录失败页面，不区分“用户不存在/密码错误”。
- 密码只在 identity 内做 BCrypt 校验；响应不回传哈希。宿主不缓存密码与哈希。

### 3.3 `POST /internal/identity/space/resolve`

供宿主每请求/每事务重验与 RLS 上下文使用。

```json
{"schemaVersion":"1.0","callerService":"legacy-host","actor":"alice",
 "space":{"kind":"ORGANIZATION","id":"org:…"},"organizationRole":"MANAGER"}
```

响应 `{"decision":"ALLOW","space":{"kind":"…","id":"…"},"organizationRole":"…","revocationEpoch":42}`；无权限时 `SPACE_MISMATCH`(409)/`ACCOUNT_DISABLED`(403)。语义等价于现 `audit_identity_space`：`requested_space=null` 返回个人空间。企业空间的 `organizationRole` 可为空，表示“按当前成员角色解析”（宿主每请求重验用）；带角色时必须与当前角色一致，否则返回 409 `SPACE_MISMATCH`，在途事务随之回滚。03-C 起宿主请求过滤器按此每请求重验并绑定已解析租户，`TenantTransactions` 在取得连接前用带角色的请求复核，连接期不再查询身份表。

### 3.4 目录写与查询

| 端点 | 调用方 | 行为与保留语义 |
|---|---|---|
| `POST /internal/identity/accounts` | legacy-host（注册页） | 用户名实际按现有库函数规则 `[a-zA-Z0-9_]{3,32}`（原宿主 Java 允许汉字但库函数拒绝，03-B 按库规则提前校验，不新增可用字符）、保留名 `admin/reviewer/viewer`、密码 ≥8 字符且 ≤72 字节、两次一致（宿主先校验）；identity 内 BCrypt 编码并创建 `role=OWNER`、个人空间 `user:<name>`；重复返回 0/`DUPLICATE_REQUEST`，不覆盖 |
| `POST /internal/identity/organizations` | legacy-host | 创建 `org:<uuid>` + 创建者 `MANAGER` 成员；同事务写本地审计事件 |
| `GET /internal/identity/spaces?space=org:…` | legacy-host | 当前 actor 的企业列表（`name/role/space`，按创建时间）；`space` 为当前企业且 actor 为 `MANAGER` 时才返回成员列表 |
| `POST /internal/identity/invitations` | legacy-host | 仅 `MANAGER`；被邀请人须已注册、可用、未加入；生成一次性邀请码（24 h），只返回一次明文码，库存 SHA-256 摘要 |
| `POST /internal/identity/invitations/accept` | legacy-host | 仅被邀请人；`used_at` 单次使用、过期拒绝；成功后插入成员并写审计；重复/过期/错配返回 `VALIDATION_FAILED` |
| `DELETE /internal/identity/memberships` | legacy-host | 仅 `MANAGER`；不得移除 `MANAGER`；撤销后 `revocationEpoch+1` |
| `GET /internal/identity/users` | legacy-host（平台 `ADMIN`） | 兼容原用户列表（`username/role/enabled`）；非平台管理员 403 |
| `POST /internal/identity/users` | legacy-host（平台 `ADMIN`） | 账号启停/角色，保留原“不能跨空间授权”条件（`team` 不得升 `OWNER`、个人空间只能保持 `OWNER`）；不改平台 `ADMIN` |

所有写操作在 identity 本地事务内完成业务行与本地 `audit_event`，并维护 `identity_revocation_epoch`；写请求还须带 `payload.idempotencyKey`，identity 用 `identity_idempotency` 在同一事务内按 `requestDigest` 去重（同 key 同摘要返回同结果，不同摘要 409 `DUPLICATE_REQUEST`）。

03-B 实现的目录动作名为 `IDENTITY_AUTHENTICATE`、`IDENTITY_SPACE_RESOLVE`、`IDENTITY_SPACE_LIST`、`IDENTITY_ACCOUNT_REGISTER`、`IDENTITY_ORGANIZATION_CREATE`、`IDENTITY_INVITATION_CREATE`、`IDENTITY_INVITATION_ACCEPT`、`IDENTITY_MEMBERSHIP_REMOVE`、`IDENTITY_USER_LIST`、`IDENTITY_USER_UPDATE`；这些动作允许空空间，签名串与 [Identity/ActionVerification](identity-action-verification.md) 1.0 相同。目录端点只接受 `callerService=legacy-host`。

## 4. 浏览器会话与访问入口（V3-03-06）

- 宿主/入口保留：`/login`（表单）、HTTP Basic、CSRF（`/internal/**` 忽略）、退出、切换企业重签 CSRF、Session Cookie 名称与超时。
- 访问入口（03-C 新建 `services/gateway`）只做**受控反向代理**：真实路由表、连接/响应超时、上游错误映射（502/503/504）、下载流式转发与大小上限；不放行业务授权判断，不缓存身份。
- 入口路由（按最长前缀）：`/document/**` → document（剥离 `/document`）、`/identity/**` → identity（剥离 `/identity`）、其余 → 宿主。上游地址来自 `GATEWAY_HOST_URL`/`GATEWAY_DOCUMENT_URL`/`GATEWAY_IDENTITY_URL`；未配置的上游按 502 关闭。超时 `GATEWAY_CONNECT_TIMEOUT_MS`（默认 2000，上限 10000）、`GATEWAY_RESPONSE_TIMEOUT_MS`（默认 15000，上限 120000）、下载上限 `GATEWAY_MAX_DOWNLOAD_BYTES`（默认 64 MiB，超限中止）。连接失败/未配置 → 502 `UPSTREAM_*`，响应超时 → 504，上游 5xx 原样透传。
- 宿主接入 identity 的环境变量：`IDENTITY_SERVICE_URL`（必填，缺失即 503 关闭）、`IDENTITY_TIMEOUT_MS`（默认 3000，硬上限 3000）、`AUDIT_INTERNAL_SECRET`（与 identity 共享，长度 ≥16）；`IDENTITY_MODE=remote` 为生产实现，`embedded` 只存在于测试源码。document 只把 `DOCUMENT_AUTHORITY_URL` 指向 identity 基址（路径仍为 `/internal/identity/verify`）。
- 健康检查分区：入口自身健康不因单个上游故障而 DOWN；`/health/upstreams` 分别报告 host/document/identity；document 故障不得让身份与其他独立页面被标记为不健康。
- 业务服务直连也不能绕过授权：宿主与 document 各自执行本域校验；入口不是唯一校验点。

## 5. 失败与竞态反例（03-C/D 实测）

| 反例 | 期望 |
|---|---|
| 禁用账号后旧 Session 继续请求 | 下一校验点 403/`ACCOUNT_DISABLED`，会话失效，不落业务事实 |
| 移出企业/改角色后旧页面提交 | 403 `MEMBERSHIP_REMOVED`/`ROLE_CHANGED`，事务内 `revalidate` 失败回滚 |
| 切换企业后携带旧 space | 409 `SPACE_MISMATCH`，不跨空间读取 |
| 伪造/过期/错受众信封、重放 nonce | 401/403 拒绝；nonce 冲突拒绝 |
| identity 宕机 | 用户动作 503；后台暂停领取；恢复后继续，不重复扣额度 |
| 邀请重复使用/过期/错账号 | `VALIDATION_FAILED`，不新增成员 |
| 注册重复用户名 | 返回未创建，不覆盖既有密码与归属 |

## 6. 与 02 桥的关系

- 02 宿主 `IdentityAuthority` 与 `InternalIdentityController` 在 03-C 改为转发 identity 或直接退役；`/internal/identity/verify` 路径与字段保持不变，document 只改 `DOCUMENT_AUTHORITY_URL`。
- 宿主仍保留注册/组织页面的兼容入口，但写操作经 identity API；03-D 停用 seed、`audit_register_account` 与组织/成员/邀请直写。
