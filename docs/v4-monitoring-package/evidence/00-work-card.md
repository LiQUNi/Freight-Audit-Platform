# 工作卡 — V4-Monitoring / Stage 00（审计）

- 阶段/批次ID、状态：V4-MON-00 / **COMPLETED**
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“阅读v4-monitoring-package，现完整授权阶段00与阶段01，完成阶段00后自动进去阶段01，完成阶段01后停止”。范围＝任务包 Stage 00 审计与 Stage 01 应用侧指标；不含 push/PR/merge/tag/release/部署用户实例/真实外发/付费模型调用；本地提交按根 AGENTS §6 门禁执行（在本阶段完整、验收通过后）。
- 分支/base HEAD、已有 staged/unstaged/untracked 保护：`trae/v4-monitoring` / `dba3335`；开工 `git status --short` 仅 `?? docs/v4-monitoring-package/`（任务包本体），无 staged/unstaged 改动；未执行 stash/reset/clean。
- 业务问题、真实入口→调用者→事务/SQL/下游：监控接入前需确认真实服务、端口、Actuator 现状、Outbox/任务状态模型与既有指标，避免按 README 猜测。
- 本批输入/输出、状态/错误/超时/幂等语义：输入＝仓库源码/POM/Compose/迁移/既有测试；输出＝[审计报告](00-audit-report.md)。本批不产生运行状态或幂等语义变更。
- 数据owner、受影响契约版本与消费者：无数据 owner 变更；未改契约；消费者不受影响。
- 允许文件（显式清单）、排除项：`docs/v4-monitoring-package/evidence/**`（新增审计文档）、`docs/v4-monitoring-package/ledger.md`；排除 `docs/v3/**`、业务源码、POM、迁移、Compose、脚本、测试。
- 白名单外必要修复：无。
- 全局不变量、spec验收ID及实际测试/DB断言映射：RLS/Outbox 原子写/Publisher Confirm/500 票块提交/Lease-Fencing/恢复/取消竞争均定位到源码与迁移；无测试执行（Stage 00 为只读审计）。
- AUTH/FIN等决策状态、待用户决定项：无 AUTH/FIN 变更；G-03（document outbox 指标）、G-05（RabbitMQ 插件）留待后续阶段决策。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：未启动任何进程/容器/数据库；未读取密钥；模型调用关闭。
- 基线/失败反例及原始输入：无。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：只读审计，无迁移/切换。
- 退出条件、风险、阻塞与恢复动作：审计事实完备且改造边界明确；风险＝后续运行证据需 Docker（Stage 01 处理）。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：只读 Git/POM/源码/迁移/Compose；未构建、未运行测试。证据见审计报告。
- Git暂存文件清单、门禁、实际commit或未提交说明：仅新增 Markdown，未 stage、未提交。
- 下一动作/交接：进入 Stage 01（应用侧指标接入）。
