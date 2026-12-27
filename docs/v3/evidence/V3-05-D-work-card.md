# V3-05-D 工作卡：迁移、对账与单写切换

## 1. 授权与范围

- 授权来源：用户 2026-12-26“完整执行 V3-05”含每批门禁后的本地提交；D 为 05 最后一批。
- base HEAD：`d2fccb7`（C 批提交）。
- 阶段/批次：V3-05-D。目标：把历史案件/资金事实复制到 dispute 服务、双向对账守住金额、撤销宿主写权限并默认远程，验证迁移前后行为一致。
- 允许路径：`work/v3-microservices/05/`（迁移与对账脚本）、`docs/v3/evidence/V3-05-D-*`、`docs/v3/ledger.md`、必要时 dispute 迁移/测试的最小修复。
- 禁止：修改历史 V1～V49；对用户 8086/8087 实例及其库操作；在未对账前撤销宿主权限；真实外发、真实退款、付费模型调用、push/部署。

## 2. 输入输出

- 输入：legacy-host 现有 `dispute_case`、`confirmed_difference`、`case_allocation`、`carrier_decision`、`refund_entry`、`claim_registration`、`legacy_case_mapping`。
- 输出：dispute 库等价数据（`origin=MIGRATED`、`migration_batch`、LEGACY `requested_amount/requested_currency` 物化）、对账全零、宿主写权限撤销、宿主默认远程。
- 错误语义：迁移幂等（`on conflict do nothing`），可重复执行；对账任一非零即失败并保留现场；迁移前禁止撤权。

## 3. 不变量与验收

- 05-02/05-03/05-04/05-05/05-06/05-07：金额、状态、版本、主键、到账与冲正关系在迁移前后完全一致（相对差额恒为 0）。
- 历史 `confirmed_difference` 无来源快照 → `source_unresolved=true`，不伪造 assessment 快照。
- LEGACY 案件 `requested_*` 由 `shipment_result.recoverable` 物化，之后冻结，不再随复算漂移。
- 单写切换后宿主 dispute 表行数不变；新动作只写 dispute。
- 宿主 `legacy_case_mapping` 与 dispute 迁移结果行数一致。

## 4. 迁移与环境

- 隔离容器 `dispute-v3-05-c-pg`（标签 `audit.scope=v5-isolated`，端口 55449），同实例双库：`platform_v3_05_c`（宿主）、`dispute_v3_05_c`（dispute）。
- 复制方式 `postgres_fdw`（同一实例跨库只读外链表 + `insert ... select`），不落中间文件，不修改源库。
- 演练顺序：宿主本地写（audit+dispute 本地）→ 生成关系与 LEGACY 案件 → 复制 → 对账 → 撤销宿主写权限 → 宿主切远程 → 读取一致性 + 新写只落 dispute。

## 5. 退出条件

- [ ] 复制脚本幂等，二次执行行数不变。
- [ ] 对账 15 项相对差额全 0，映射行数一致。
- [ ] 撤权后宿主直写被拒；远程模式读取金额/状态/到账不变。
- [ ] 切换后新案件仅写 dispute，宿主 dispute 表零变化。
- [ ] `mvn -B clean verify -Daudit.testcontainers=true` 全绿（含 C 批遗留 `ReconciliationRabbitHttpTest`）。
- [ ] D 报告、ledger §12、交接文档更新，逐文件提交并补录 B/C/D SHA。
