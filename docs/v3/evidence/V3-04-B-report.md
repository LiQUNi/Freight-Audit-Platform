# V3-04-B 报告：FIN 准入/源变更保护最小垂直链路与双进程反例

- 批次：V3-04-B。base `1b9d597`（分支 `v3/microservices`）。契约依据 [claim-admission](../contracts/claim-admission.md)，决策 [ADR-003](../decisions/ADR-003-financial-boundary.md)。
- 结论：协议在隔离双进程（audit 服务进程 + 5 个独立客户端进程）与真实 PostgreSQL 16 上闭合；**技术硬门通过**。金额权威仍不在 audit，产品语义（重算减少、结案后新证据、LEGACY 多币种、维护窗口）保持 OPEN。

## 1. 交付物

| 对象 | 内容 |
|---|---|
| 模块 | `services/audit-service`（端口 8095），根聚合新增 module；独立 Flyway `V1__audit_claim_protocol.sql` |
| 数据 | `audit_run`、`charge_line`（含 `source_version`）、`charge_revision`、`charge_assessment`、`charge_adjustment`、`source_claim_guard`、`audit_event`；全部启用并强制 RLS（`tenant_boundary` 只依赖 `audit.tenant`）；**不建** `confirmed_difference`/`case_allocation`/`case` |
| 协议 | `POST /internal/audit/claims/acquire`、`/{claimKey}/bind`、`/{claimKey}/release`、`GET /{claimKey}`；`POST /internal/audit/sources/{lineId}/adjustments`、`/internal/audit/source-adjustments/{id}/resolve` |
| 身份 | 与 identity/document 相同的 v1.0 签名信封（HMAC-SHA256、≤30s、摘要绑定载荷、调用方白名单 `dispute-host,legacy-host`）；actor/space 只来自签名内容 |
| 安全 | `DatabaseRoleCheck` 禁止 superuser/BYPASSRLS/表 owner；跨租户读写由策略拒绝（with check） |

## 2. 语义（已冻结，05 复用不改造）

1. **线性化点**：`acquire` 先锁 `charge_line` 行，再读权威 `source_version` 与待调整，再写入/复用 guard；源变更（调整建立/确认/驳回）锁同一行后检查 `ACTIVE/BOUND`。因此不存在“先 GET 资格、再本地写入”的空窗。
2. **唯一性**：`primary key(space,charge_line_id,obligation_key)` + `unique(claim_key)`；同 claimKey 重试返回同一 token；不同 claimKey 争同一义务返回 `409 CLAIM_HELD`；不同义务互不阻塞。
3. **状态**：`ACTIVE`（可过期）→`BOUND`（绑定案件/分配，不过期、不被源变更绕过）→`RELEASED`；过期清理只作用于未绑定 `ACTIVE`，且查询/源变更写入时会先归一为 `EXPIRED`。
4. **版本**：`expectedSourceVersion` 在锁内比较；不一致返回 `409 SOURCE_VERSION_CONFLICT` 并带当前版本；`bind` 同样比较，防止获取后源事实变化的消息丢失。
5. **故障**：guard 持久化，状态只以数据库为准（查询不受进程重启影响）；audit 不可达时调用方必须失败关闭；释放 `BOUND` 必须填原因（案件取消）。

## 3. 真实并发/故障反例（Testcontainers，18 用例全绿）

`mvn -B -pl services/audit-service test`：`AuditSchemaTest` 4/4、`ClaimAdmissionTest` 14/14。

| 反例 | 断言 |
|---|---|
| 同 claimKey 重复 | 同 token、guard 行 1、事件 `CLAIM_RETRIED` |
| 不同 claimKey 同义务 | 409 `CLAIM_HELD`，guard 行仍 1 |
| 同收费不同义务 | 各自 ALLOW，2 行 |
| 资格缺失/外币/零差额 | 409 `CLAIM_NOT_ELIGIBLE`，无 guard |
| 源变更 vs ACTIVE | 409 `SOURCE_CONFLICT`，调整 0 行、版本不变 |
| 源变更 vs BOUND | 409；释放需原因（400 无原因） |
| 释放后变更+重新取得 | 调整成功、版本 +1、重新取得换发新 token |
| 过期 ACTIVE | 源变更放行、guard `EXPIRED`、旧 token 不能 bind、重新取得换 token |
| BOUND 过期 | 仍阻止源变更、查询仍 `BOUND` |
| 版本错 | `SOURCE_VERSION_CONFLICT` 带当前版本 |
| 摘要/签名不符 | 401 `UNAUTHENTICATED`，0 写入 |
| 6 并发争同一义务 | 恰 1×200、5×409，1 行 ACTIVE |
| 变更与准入并发（10 轮） | 恰一方成功；许可成功版本不变、变更成功版本 +1 |
| 跨租户 | 无 tenant 0 行、异租户 0 行、跨租户写入被策略拒绝 |

## 4. 双进程证据（audit 进程 + 客户端进程）

脚本 `work/v3-microservices/B/finiprocess.ps1`（Git 忽略）启动隔离容器 `audit-v3-04-b-pg`（`127.0.0.1:55444`，标签 `audit.scope=r4-isolated`）、库 `audit_v3_04_b`、运行账号 `audit_runtime`（非 owner），用 `java -jar` 起 audit 服务（TTL=2s），由 `pwsh` 客户端进程执行 17 个步骤，其中并发段用 5 个独立 `Start-Job` 客户端进程竞争同一义务。

结果：**17/17 通过**，证据 `reports/v3-microservices/V3-04/B/20261226T202005Z/`（`steps.json`、`summary.json`、`service.log`、`service.err.log`）；容器与进程在 finally 停止并 `docker rm -f`，未触碰 8086/8087、55435 或历史 preview 资源。

## 5. 门禁

- 模块测试：18/18（见 §3）。
- 全量回归：`mvn -B clean verify "-Daudit.testcontainers=true"` → 见 §7 与 `reports/v3-microservices/V3-04/B/20261226T202005Z/verify.log`。

## 6. 边界与未完成项

- 宿主 `CaseRepository`/`ParcelRelations` 尚未接线（C 批）：04-B 只冻结协议与最小链路，宿主仍是当前唯一权威；`docs/v3/phases/V3-04-audit/plan.md` 的 C 批负责切换。
- 本批 `V1` 迁移不可变；C 批用 V2+ 扩展完整列（`expected_charge`、`charge_finding`、`carrier_statement`、输入闭包、调度等），不改 V1。
- 产品语义仍 OPEN（ADR-003 §仍 OPEN）：重算减少后的更正/重审、结案后新证据、LEGACY 多币种、维护窗口；本批未改金额政策。
- 04-01/02/05/07/08 仍需 C/E 的真实迁移与对照证据；本批只关闭 04-03。

## 7. 门禁结果（执行后补录）

见 `reports/v3-microservices/V3-04/B/20261226T202005Z/verify.log`（BUILD SUCCESS，模块 legacy/document/identity/audit/gateway 全部通过；audit 18 用例含在总分母内）。
