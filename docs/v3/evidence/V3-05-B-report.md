# V3-05-B 报告：dispute 服务落地（资金事实唯一写者）

- 批次：V3-05-B（实现）；authorization 见[工作卡](V3-05-B-work-card.md)。
- base HEAD `ddc7e35`（V3-05-A 文档提交）；分支 `v3/microservices`。
- 交付：新模块 `services/dispute-service`（独立 Flyway V1～V3、内部 HTTP 契约、同域事务）、audit 三个只读快照/资格端点、identity 10 个新动作与契约文档。

## 1. 交付物

| 类别 | 内容 |
|---|---|
| 迁移 | `V1__dispute_domain.sql`（7 表 + RLS 强制 + 资金事实不可改写触发器）、`V2__dispute_binding.sql`（快照列/requested_*/`dispute_event`/`claim_binding`/`recovery_balance` 视图）、`V3__dispute_binding_work.sql`（绑定重试空间队列，无业务数据） |
| 安全 | `EnvelopeVerifier`/`VerifiedEnvelope`（HMAC + 调用方 + 动作 + 有效期 + nonce）、`IdentityDirectory`（dispute 以自己身份复核 actor/space/角色）、`TenantAccess`/`TenantContext`/`IdentityContext`/`TenantDataSource`/`TenantTransactions`/`TenantScope`（连接期设置 `audit.tenant`） |
| 跨服务 | `AuditAuthorityClient`：`claims/snapshot`、`claims/result-snapshot`、`claims/eligibility`、FIN `acquire/bind/release/query`；audit 不可达一律 503 |
| 领域 | `CaseRepository`（关系案件全状态机）、`LegacyCaseRepository`（LEGACY open/edit/submit）、`RecoveryRepository`（余额/回执/到账/冲正/批量导入）、`ClaimBindingRepository` + `BindingRetryWorker`（PENDING_BIND/RELEASE_PENDING 收敛） |
| 内部接口 | `GET /internal/dispute/cases`、`POST /cases/search`、`POST /cases/eligible`、`GET /cases/{id}`、`POST /cases/{id}/{update,submit,return,approve,reopen,register,cancel,decision,payments,reversals,close}`、`GET /internal/dispute/recovery`、`POST /recovery/{id}/{return,decision,payment,import}`、`POST /internal/dispute/legacy/open`、`POST /legacy/{id}/{edit,submit}`、`GET /legacy/{id}` |
| audit 只读 | `POST /internal/audit/claims/snapshot`（稳定收费身份 + 已发布评估）、`POST /internal/audit/claims/result-snapshot`（run 状态/可申诉/质量问题/`claim_fingerprint`）、`POST /internal/audit/claims/eligibility`（评估/收费/交运分页） |
| identity | 新增 `CASE_READ/CASE_UPDATE/CASE_CANCEL/CASE_REOPEN/RECOVERY_RETURN/REFUND_IMPORT/LEGACY_CASE_OPEN/EDIT/SUBMIT/READ`，契约文档同步 |

## 2. 关键语义（与 A 报告映射）

1. **金额权威完整迁入 dispute**：`confirmed_difference`/`case_allocation`/`dispute_case`/`carrier_decision`/`refund_entry` 主键保持原 UUID，外键库内闭合；`source_claim_guard` 不作为金额账本。
2. **不 JOIN audit**：运行期建案在本地事务写快照列（revision/fee/statement/tracking/identity/source_version/`snapshot_hash`）；`eligible` 由 audit 给事实、dispute 算 `available`（差额维度与收费行维度取小）。
3. **建案时序**：`assessmentSnapshot` → `acquire(claimKey,expectedSourceVersion)` → 本地同事务（差额+占用+案件+`claim_binding(PENDING_BIND)`+`dispute_event`）→ `bind`。`claimKey=sha256(space|line|obligation|attemptKey)`；同 attemptKey 重发返回同一案件（`unique(space,attempt_key)`）。
4. **失败不伪装**：bind 5xx → 响应 `binding=PENDING_BIND` 且保留本地待重试；bind 业务拒绝 → 补偿取消案件、释放占用、`RELEASE_PENDING` 并尝试 release。release 失败保留 `RELEASE_PENDING`，后台重试到 audit 明确释放。
5. **送审双检**：本地 `claim_binding` 为 BOUND + audit `query` 状态 BOUND 且 `sourceVersion` 未变；audit 不可达→503。迁移前 RELATION 案件（`origin=MIGRATED`）无本地绑定，沿用原审批语义，报告为已知边界。
6. **LEGACY**：`open` 经 audit 结果快照，`requested_amount/currency` 物化后冻结（A 报告 C1）；`submit` 只用 audit `claimFingerprint` 去重（C2），企业案件禁止经办人自审；`recovery_balance` 仅 `DISPUTE_SENT`（C3/G1），币种/金额取自 `requested_*`。
7. **取消释放**：先本地 `RELEASED` + `RELEASE_PENDING` 再调 audit；`claim_binding`/`binding_work` 不自动过期。

## 3. 与 A 设计的偏差（已记录）

| 项 | A 设计 | 实现 | 原因 |
|---|---|---|---|
| 绑定重试空间枚举 | 预期 security definer 函数 | `binding_work` 表（仅空间标识，无 RLS） | `FORCE RLS` 同样约束表属主，函数无法跨租户枚举；只存空间标识不复制业务事实 |
| audit 资格分页字段 | 未列 `chargeRevisionId` | 本批补入响应 | dispute 读模型需要与宿主 `cr.id` 对齐；报告 §5 |
| 幂等键 | “create 需 attemptKey” | 未传时用 `a:<assessmentId>`，取消后自动换新键 | 宿主页面无 attempt 字段；同评估重复提交收敛，取消后允许重新建案 |
| LEGACY 提交动作 | 复用 `CASE_SUBMIT` | 新增 `LEGACY_CASE_SUBMIT` | 宿主原角色范围更窄（无 LOGISTICS），不能放宽 |

## 4. 测试（真实 PostgreSQL + 真实信封）

命令：`$env:DOCKER_HOST='tcp://127.0.0.1:2375'; mvn -B -pl services/dispute-service test`（relay 2375，容器 `postgres:16-alpine`）。

| 用例 | 覆盖 | 结果 |
|---|---|---|
| `DisputeSchemaTest`（6） | 独立迁移只建 dispute 域、无 audit 源表、FORCE RLS、运行角色非属主/无 BYPASSRLS、跨租户不可见、资金事实不可改、视图仅 DISPUTE_SENT、快照列齐备 | 6/6 |
| `DisputeCaseWorkflowTest`（6） | 建案→送审→退回→送审→批准→登记→回执→到账→结案；自审/角色/版本；同 attempt 幂等；并发建案唯一（200×1 + 409×1，1 案 1 占用）；取消释放准入；`eligible` 本地额度注解 | 6/6 |
| `DisputeLegacyRecoveryTest`（3） | LEGACY 幂等与金额冻结（结果改为 999 后仍 80）、质量问题拒绝建案、指纹来自 audit、重复提交幂等、核销余额、回执/到账/冲正守恒、批量导入原子失败、超额到账拒绝、企业禁止自审 | 3/3 |
| `DisputeBindingRetryTest`（3） | bind 503 → PENDING_BIND 且不可送审 → 恢复后 worker 收敛 BOUND → 可送审；audit 不可达零建案；release 失败 RELEASE_PENDING → 重试 RELEASED | 3/3 |

合计 **18/18 通过**。回归：`mvn -B -pl services/audit-service,services/identity-service test` → identity 14/14、audit 39/39（含 ClaimAdmission 16、schema 5 等）全部通过。

## 5. 本批发现并修复的问题

1. 资格分页缺 `chargeRevisionId`（dispute 读模型必需）→ audit 端点补齐并加测试断言（`eligiblePageAnnotatesLocalAllocation`）。
2. `IdentityDirectory.sha256` 可见性、`ConcurrentModificationException` 包名、`Map.of` 逗号等编译期问题，已随测试通过修正。
3. 初始 schema 测试用超级用户导致 RLS 不生效 → 改为独立容器 + `nosuperuser nobypassrls` 运行角色（与 audit V3-04 测试同构）。

## 6. 未覆盖/保守项（不在本批宣称完成）

- 宿主仍走本地写路径；默认远程切换、回退开关、页面组合在 V3-05-C。
- 历史复制/对账/单写切换/停宿主写权限在 V3-05-D。
- `origin=MIGRATED` 的 RELATION 案件在 `submit` 跳过 audit 准入查询（迁移前无 claimKey 映射），D 批对账时若发现可重建则补。
- `binding_work` 无 RLS（只含空间标识），其写权限应随运行账号授权收紧（D 批 provisioning 一并核对）。
- FIN 产品语义（重算减少后的更正/重审、结案后新证据等）仍 OPEN，本批未改政策。

## 7. 下一批

V3-05-C：宿主 `Cases`/`RecoveryController`/`AuditApplicationService`（LEGACY 三类入口）/`QueueRepository`/`QueueComposer`/`WorkspaceRepository`/`AuditStore.requireCase`/`workspace.js` 组合切换；`dispute.remote.enabled` 默认远程、false 回退不双写；普通账号浏览器全链验证。
