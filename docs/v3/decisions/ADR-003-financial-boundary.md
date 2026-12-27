# ADR-003：核验来源与索赔账本的跨服务并发边界

状态：OPEN（跨库硬门；金额政策未变更、未获新批准）。V3-01-C 已冻结依赖事实与候选协议方向，逐字段契约见 [ClaimAdmission](../contracts/claim-admission.md)，04-B 用双进程反例闭合。

## 实际共享事务

CaseRepository.create 读取 COMPLETED run、assessment 的 RATED/VALID/ELIGIBLE、charge identity/shipment/currency；lockLine 锁 charge_line，requireNoPendingAdjustment 查调整；confirmedDifference 按稳定行/义务确认，allocationLimit 汇总 RESERVED/REGISTERED。submit 等再次检查来源。源事实改变与案件金额占用的保护不只存在于 dispute 包。

V3-04 把收费/调整搬到 audit 后，剩余案件宿主已经跨库；不能到 V3-05 才处理这些约束，也不能保留运行账号跨库写作为“临时完成”。

## 不可接受的替代

- 收到旧 AuditResultPublished 就直接给新额度。
- 先远程 GET 资格再无保护本地 INSERT：存在检查后源事实变化的窗口。
- 用 Redis 锁替代权威金额、任意自动过期/补偿释放已登记占用。
- 以新 assessment/run ID 重新确认同一收费金额，或变更异常类别绕过稳定身份限额。
- audit 和 dispute 各保存一份可写占用账本，再靠事件最终对齐。

## 必须冻结的决定

1. 金额权威：建议 confirmed_difference、allocation、case、decision/refund 同在 dispute，audit 只拥有收费和已发布计算。04 时权威可先留剩余案件宿主，05 再整体迁移。
2. 并发协议：为 ClaimAdmission 与 SourceMutationGuard 设计同一稳定chargeLine/obligation上的可恢复串行协议，明确双方写入前的持久保护、顺序/版本、超时状态查询、失联拒绝、崩溃清理和转交。可评估主导协调/持久许可等实现；必须以反例证明不是普通 read-then-write。
3. 资格在什么线性化点确定，pending adjustment/新复算/合同与收费修订到达时哪些动作允许、哪些409或待处理；保留现有语义，改变则需用户明确产品决定。
4. 已确认/已登记差额遇到后续重算减少、来源修订和新证据时，延续既有锁定/更正/重审行为；没有明确支持的新增动作不自动开放。
5. 历史 LEGACY、不同币种、未识别收费身份及不能映射旧案如何保守处理；新关系仅 CNY 的现有限制不能顺带放宽。

## V3-04-B 补充（2026-12-26）：技术协议冻结，产品语义仍 OPEN

在隔离双进程（audit 服务 + 5 个客户端进程）与真实 PostgreSQL 16 上闭合 [claim-admission](../contracts/claim-admission.md) 的最小垂直链路：

- **冻结事实**：许可行 `primary key(space,charge_line_id,obligation_key)` + `unique(claim_key)`；`acquire` 先锁收费行、再读权威 `source_version` 与待调整、再写许可（线性化点）；源变更（调整建立/确认/驳回）锁同一行并拒绝 `ACTIVE/BOUND`；`bind` 前再次比较版本；过期只作用于未绑定 `ACTIVE`；`BOUND` 只能由调用方带原因释放；同 claimKey 幂等、不同 key 争同一义务 409。
- **证据**：`services/audit-service` 18 个用例（含 6 并发争同一义务、变更与准入 10 轮竞争、过期/旧令牌/跨租户）全绿；双进程脚本 17/17 步（`reports/v3-microservices/V3-04/B/20261226T202005Z/`）。
- **明确不改**：audit 不保存 `confirmed_difference`/`case_allocation`/案件金额；金额上限仍由 dispute 本地权威计算。协议只证明“有效操作至多一次、金额不超限、拒绝可诊断”，不证明产品政策。
- **仍未关闭**：重算减少后的更正/重审、结案后新证据、LEGACY 多币种与未识别收费身份、维护窗口与在线迁移。04-C 起可在宿主接线，但上述选择在实现中默认保持现语义，变更需用户批准。

## 关闭证据与停点

V3-01-C 产出共享事务/反向触发器依赖图和待决策清单；V3-04-B 在隔离双进程建立协议反例与可恢复原型并冻结 ADR，才可迁 audit 库。金额政策变化必须先批准；不能在文档里默认批准。

必须覆盖：两个案件竞争、同收费换类别/跨run、adjustment 与 create/submit 竞争、重复/乱序消息、响应丢失、协调者退出/恢复、许可过期、旧执行者、重算后旧案继续核销。安全结果须“有效操作至多一次且金额不超限，拒绝/待处理可诊断”；不以仅压测无异常证明。

关联验收：V3-01-05、V3-04-03/07/08、V3-05-01～07、V3-INV-08/09/10/16。如果不能在不改变业务含义下设计可验证协议，停在当前分析批次向用户说明选项，不降低断言。

## V3-01-C 补充（2026-12-26）

**已核实依赖事实**（详见 [ClaimAdmission](../contracts/claim-admission.md) §1 与 [data-ownership](../data-ownership.md) §7）：

- create 同事务 JOIN `charge_assessment`/`audit_run`/`charge_revision`/`charge_line`/`parcel_shipment`，`lockLine` 锁收费行，`requireNoPendingAdjustment` 查调整，`confirmedDifference` 按 `charge_line+obligation_key` 唯一，`allocationLimit` 同时受差额与收费行限额约束。
- submit 复查每个 allocation 来源行的待调整；register/decision/payment/reverse/close 锁流水并保持净到账/冲正/结案约束。
- 源写入（调整/重复复核/合同与收费修订）由 V35 源事实守卫与 manifest 锁拒绝已冻结来源。

**候选协议方向（04-B 冻结，05 迁移）**：

1. 金额权威不变：`confirmed_difference`/`case_allocation`/案件与回执流水仍在 dispute；audit 只保留收费与已发布计算。
2. 用持久 `claimKey` + audit 侧 `source_claim_guard` 串行化：acquire（资格线性化点，校验 run/assessment/line/无待调整）→ dispute 本地金额限额与建案 → bind（guard 绑定案件）→ release；guard 不是金额账本，`BOUND` 不接受自动过期释放。
3. 源写入遇到 `ACTIVE/BOUND` guard 返回 409 或待处理，保持现有语义；audit 不可达时 dispute 拒绝建案（fail closed），响应丢失用同 claimKey 查询。
4. 已确认/已登记差额遇到重算减少、新证据、LEGACY/多币种保持现状；新增动作需用户批准。

**硬门**：04-B 未在隔离双进程证明“有效操作至多一次、金额不超限、拒绝可诊断、0 跨租户/0 超额/0 半批”，04 不得把 audit 迁出跨库；05 迁移前完成在途案件/占用与写后回退演练。

**仍 OPEN**：重算减少后的更正/重审策略、结案后新证据动作、LEGACY 多币种扩展、维护窗口。本阶段未改金额政策，也未获得批准。

## V3-05-A 补充（2026-12-27）：历史映射冻结，产品语义仍 OPEN

在只读盘点（[V3-05-A 报告](../evidence/V3-05-A-report.md)）基础上冻结迁移设计，不改任何金额/权限语义：

- **金额权威整体迁 dispute**：`dispute_case`（24 列）、`confirmed_difference`（11 列）、`case_allocation`（7 列）、`carrier_decision`（8 列）、`refund_entry`（9 列）、`claim_registration`（3 列）、`legacy_case_mapping`（8 列）与 `recovery_balance` 视图整体迁入 dispute 库；**主键 UUID 不变**，以保证 audit 侧 `source_claim_guard.bound_case_id/bound_allocation_id` 仍有效。
- **跨库 FK 处理**：删除 `confirmed_difference → charge_assessment`/`charge_line`、`dispute_case → shipment_result` 的 FK，改为 `source_snapshot`（稳定收费身份/已发布计算/义务/交运/结果/许可/迁移标记）+ `source_snapshot_hash`；额度仍只由本地 `confirmed_difference`/`case_allocation` 计算。
- **快照化导致的唯一行为差异**：旧 `claim=coalesce(claim_amount, shipment_result.recoverable, 0)` 的**动态**回退在拆库后改为迁移时物化、之后冻结；这是 spec“旧案余额/回执/币种精度不变”的直接结果，不视为金额政策变更，但必须在 B 批报告中显式声明。
- **对账硬门**：迁移与切换以 §7 的双向断言闭合（主键集合相等、逐 space 金额/摘要相等、7 条业务守恒、反向无新增业务行、不可映射收费身份不得以新 id 重开额度）；任一失败即停止，不进入 C/D。
- **仍在 05 保持现状、不得实现中改变**：重算减少后的更正/重审、结案后新证据、LEGACY 多币种扩展、维护窗口与在线迁移（四项 OPEN）；`recovery_balance` 仅覆盖 `DISPUTE_SENT`；`recovery/return` 只写退回原因不改状态；旧 LEGACY 建案不校验稳定收费身份。
