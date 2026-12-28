# V3-06-D 工作卡（06-09 最终复核与交付）

## 1. 授权与范围

- 用户授权：2026-12-27 原文“完整授权06阶段，完整完成06所有后才能停止”；V3-06 A→B→C→D 顺序实施，含门禁后本地提交；不含 push/merge/tag/release/部署用户 8086/8087 实例/真实外发/付费模型调用/真实退款。
- 阶段/批次：V3-06-D（06-09），状态 PASSED（最终交付复核完成，达到授权终点）。
- base HEAD：`404d26a`（C 文档提交；C 实现 `2606c28`）；分支 `v3/microservices`。
- 允许路径：`docs/v3/evidence/V3-06-D-*.md`、`docs/v3/handoff/V3-06.md`、`docs/v3/handoff/README.md`、`docs/v3/delivery/README.md`、`docs/v3/ledger.md`、`docs/v3/README.md`；证据 `reports/v3-microservices/V3-06/D/<stamp>/`；临时文件 `work/v3-06-d/`。
- 禁止：新增业务功能、改 V3 规格/阈值、改 V1～V51 历史迁移、push/merge/tag/release/部署用户实例/真实外发/付费调用/真实退款。

## 2. 输入与复核项

- 输入：A 报告/证据（`20261227T155345Z`）、B 报告/证据（`20261227T184200Z`）、C 报告/证据（`20261227T215220Z`）、`docs/v3/phases/V3-06-delivery/{intent,spec,plan}.md`、`docs/v3/validation.md`、`docs/v3/test-matrix.md`、`docs/v3/ledger.md`。
- 复核项：06-01～06-09 必选验收证据齐全与一致；最终源码完整离线回归；证据摘要/哈希；秘密/PII 扫描；来源与许可；实际本地提交清单与已测源码一致；演示脚本说明；事实简历；最终报告/交接/台账；确认未 push/release/真实外发。
- 证据目录：`reports/v3-microservices/V3-06/D/20261228T100408Z/`（`evidence-summary.json`、`secret-scan.json`、`license-check.json`、`commits.txt`）。

## 3. 风险与退出条件

- 风险：B 批证据生成于 `e302986`，C 批仅改 audit 性能配置/新增 V5 性能索引/宿主可配置超时（默认不变），需做影响评估并记录；C 单体证据生成于 audit 专属修复之前（单体不加载 audit-service/audit 迁移，host 默认超时不变）；不把历史证据冒充最终源码重跑。
- 退出条件：06-01～06-09 逐条有证据与结论；最终源码 verify 323/0F/0E/8S exit=0；秘密扫描 CLEAN；无新增依赖/真实数据；演示脚本说明/事实简历/已知限制/交接/台账齐全；D 文档逐文件 stage 本地提交；停止，不自动推进。

## 4. 执行结果

- 复核矩阵、哈希摘要、秘密/许可结果、架构取舍与已知限制见 [V3-06-D 最终报告](V3-06-D-report.md)。
- 交接见 [V3-06 交接](../handoff/V3-06.md)；台账 §13 已更新；演示脚本说明见 [交付手册](../delivery/README.md) §6～§10。
- D 批只写文档与采集证据，不改业务源码；最终源码树与 C 实现提交 `2606c28` 一致（D 文档提交仅改 `docs/v3/**`）。
