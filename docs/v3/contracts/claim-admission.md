# ClaimAdmission / SourceMutationGuard 契约（FIN）

关联决策：[ADR-003](../decisions/ADR-003-financial-boundary.md)。状态：**技术协议已冻结（V3-04-B，2026-12-26），产品语义仍 OPEN**。本文件是协议与依赖事实；实现见 `services/audit-service`（V1 迁移 + 内部接口），05 迁移复用不改造。

## 1. 现状依赖（实测）

`CaseRepository` 在同库同事务内完成：

| 动作 | 读取/锁定 | 守卫 |
|---|---|---|
| create | `charge_assessment`+`audit_run`（COMPLETED/RATED/VALID/ELIGIBLE）+`charge_revision`+`charge_line`（稳定身份）+`parcel_shipment`，要求 `difference>0`、CNY | `lockLine`（`for update`）、`requireNoPendingAdjustment`、`confirmedDifference`（charge_line+obligation 唯一）、`allocationLimit`（差额与收费行双重限额） |
| submit | 每个 allocation 的来源行 | 复查待调整，分配金额=申诉金额 |
| register/decision/payment/reverse/close | `carrier_decision`、`refund_entry` | 锁定流水、净到账≤认可、冲正至多一次、结案净到账=认可 |
| 受影响源写入 | 调整/重复复核/合同与收费修订 | V35 源事实守卫与 manifest 锁拒绝已冻结来源 |

拆库后这些检查不再能靠同库锁完成；**不能**用“先远程 GET 资格，再本地 INSERT”替代。

## 2. 候选协议（04-B 冻结，05 迁移）

原则：audit 保留已发布计算与源事实（不新增可写金额账本）；dispute 保留 `confirmed_difference`、`case_allocation` 与案件金额权威；两者之间用**可恢复的持久许可**串行化，而非缓存或自动释放。

### 2.1 对象

- `claimKey`：dispute 生成，稳定覆盖 `space + chargeLineId + obligationKey`（同一义务至多一个有效索赔键）。
- `PublishedAssessmentSnapshot`：audit 只读快照（publishedRun、assessment、稳定 chargeLine、币种、差额、资格、源修订版本、证据摘要）。
- `source_claim_guard`（audit 本地表，非金额账本）：`space, chargeLineId, obligationKey, claimKey, sourceVersion, state(ACTIVE|BOUND|RELEASED|EXPIRED), expiresAt, boundCaseId`，唯一约束保证同义务单许可。

> V3-05-A 澄清（实现事实，见 `ClaimGuardRepository.acquire`）：“同一义务至多一个有效索赔键”指状态为 `ACTIVE`/`BOUND` 的键；`RELEASED`/`EXPIRED` 后新的建案尝试使用新 `claimKey`，guard 行仍按 `(space, charge_line_id, obligation_key)` 唯一并被复用，`claim_key` 随之更新。


### 2.2 时序

```text
dispute                         audit
  |-- 1. 本地 claim_intent(claimKey)（幂等） --------------->|
  |-- 2. ClaimAdmission.acquire(claimKey, line, obligation, |
  |       expectedSourceVersion, assessmentId) ------------->|  事务：校验 run/assessment/line/无待调整
  |                                                          |        插入/复用 guard(ACTIVE)，返回 token+version
  |<-- guardToken, sourceVersion ----------------------------|
  |-- 3. 本地事务：sourceVersion 一致 → confirmed_difference |
  |       按 chargeLine+obligation 幂等 → allocationLimit    |
  |       本地计算 → 建案 + allocation(RESERVED)/提交         |
  |-- 4. ClaimAdmission.bind(claimKey, caseId, allocationId)->|  guard→BOUND（只读投影，供源写入判断）
  |<-- ok -----------------------------------------------------|
```

### 2.3 请求/响应示例（schema 1.0，04-B 冻结）

```json
{
  "schemaVersion": "1.0",
  "operationId": "4a1c…",
  "idempotencyKey": "claim:org:7d2a…:line:9b3e…:obligation:EXPECTED",
  "claimKey": "sha256:77af…",
  "space": "org:7d2a…",
  "chargeLineId": "9b3e…",
  "obligationKey": "EXPECTED",
  "assessmentId": "d2c0…",
  "publishedRunId": "5e18…",
  "expectedSourceVersion": 12,
  "currency": "CNY",
  "difference": "2.00"
}
```

```json
{
  "schemaVersion": "1.0",
  "operationId": "4a1c…",
  "decision": "ALLOW",
  "guardToken": "g:0f61…",
  "sourceVersion": 12,
  "expiresAt": "2026-12-26T06:20:00Z"
}
```

`difference` 仅作报告与一致性校验，**不是** audit 侧金额账本；金额上限仍由 dispute 的 `confirmed_difference`/`case_allocation` 计算。

- **线性化点**：第 2 步的 guard 获取是资格线性化点；第 3 步的金额限额由 dispute 本地权威计算，保证不是“两本账”。
- **释放**：案件取消/分配释放 → dispute 调 `release(claimKey)` 使 guard `RELEASED`；guard 过期只对 `ACTIVE` 且未绑定生效，且需向 dispute 查询 claim 状态，不允许自动释放已 `BOUND` 的占用。
- **源事实保护**：audit 的调整/重复复核/合同与收费修订写入前查询同 line 的 `ACTIVE/BOUND` guard；存在即 409 `SOURCE_CONFLICT`（保持现语义），或进入待处理，不得部分提交。
- **超时/丢失**：dispute 用同 claimKey 重试 `acquire` 得到同一 guard；audit 不可达 → dispute 关闭失败（不建案、不写 allocation）；响应丢失 → 以 `claimKey` 查询状态，禁止换 key 重试。
- **崩溃**：guard 行持久化；协调者退出后由重试/查询恢复；过期清理只处理未绑定 intent，并记录审计。
- **旧执行者**：guard 带 `sourceVersion`，若源在获取后变化（理论上被 guard 阻止），绑定失败并要求重新确认资格。

## 3. 资格与来源版本

- 资格使用 audit 的已发布 `audit_run`/`charge_assessment`（RATED/VALID/ELIGIBLE）与稳定 `charge_line`；`shipment_result` 旧回退只在 LEGACY 兼容投影内，不作为新案金额来源。
- 币种：新关系案件仅 CNY 不变；LEGACY 多币种/未识别收费身份按现有保守处理，不因拆分放宽。
- pending adjustment：保持“存在未关联补收/冲销即拒绝建案/送审”，拆库后由 guard 与源写入双向检查。
- 已确认/已登记差额遇到重算减少、新证据、来源修订：维持既有锁定/更正/重审行为；新增动作须用户批准。

## 4. 不可接受的替代（重申）

- 收到旧 `AuditResultPublished` 就直接给额度。
- 先远程查询资格、再无保护本地 INSERT。
- 用 Redis 锁/自动过期/补偿释放已登记占用。
- 以新 assessment/run ID 重新确认同一收费金额，或换异常类别绕过稳定身份限额。
- audit 与 dispute 各存一份可写占用账本靠事件对齐。

## 5. 关闭证据与停点

| 项 | 要求 | 阶段 |
|---|---|---|
| 双进程反例 | 两案争同收费、同收费换类别/跨 run、adjustment 与 create/submit 竞争、响应丢失、协调者退出、许可过期、旧执行者、重算后旧案继续核销 | 04-B 隔离双进程，真实 DB 结果 |
| 金额硬门 | 有效操作至多一次、金额不超限、拒绝/待处理可诊断；0 跨租户/0 超额/0 半批 | 04-B |
| 迁移 | 先只读影子校验、单写切换、在途案件/占用不释放、写后回退演练 | 05-D |
| 条件 | 04-B 未闭合 → 04 跨库停；05 未批准金额政策变化 → 停 | — |

安全结果不接受“仅压测无异常”作为证明。

## 6. 仍 OPEN 的产品项（需用户批准才可变）

1. 重算减少既已确认/已登记差额时的处理（锁定/更正/重审的选择与用户可见提示）。
2. 新证据到达后是否允许重开已结案金额动作。
3. LEGACY 多币种与未识别收费身份的未来映射扩展。
4. 维护窗口长度与是否允许在线迁移（默认受控窗口，需批准）。

本阶段不改变上述语义；ADR-003 保持 OPEN，等待 04-B 反例与决策记录。
