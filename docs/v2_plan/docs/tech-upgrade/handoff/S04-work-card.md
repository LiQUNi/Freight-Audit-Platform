# S04 工作卡 · 最终整体验收与交付

- 批次 / 授权 / UTC：S04 / 用户本次明确授权完整 S04，按 `06-final-verification.md` / 2026-12-18T12:48:37Z。
- base HEAD / branch / dirty：`a51eb1bfb6fe0d1b5e3fccbe413d5c219a9970e5` / `main` / 用户已有 `AGENTS.md` 修改与 `v2_plan/`→`docs/v2_plan/` 迁移未提交，全部保护，不 stash/reset/暂存。
- 上一批交接与证据：S03-D PASSED（`6dd24249a4c1cea0a181d6575d87779d572c6cf5`，文档提交 `4b10d98`），阶段交接 `handoff/S03.md`，证据 `reports/tech-upgrade/S03-D/20261218123712/`；S02-D PASSED（`8f21e1a`），S01 全部 PASSED。
- 业务入口与当前行为：最终 JAR 的构建/离线回归、Fresh DB 全迁移与 V34 备份升级、JVM/Compose 部署、14 组普通账号浏览器主流程、S02 多进程故障集群、S03 两 JVM 共享配额与 Redis 故障、混合并发/性能、可观测性与安全审计、隔离备份/回滚演练。
- 目标：不新增技术栈或业务功能；关闭 S01–S03 已实现能力的跨阶段回归、部署、证据缺口，形成 FINAL-01～06 与 BASE-01～10 的最终证据和可复现交付。
- 允许改动：新增 S04 验收/迁移/并发/回滚脚本（`scripts/`）、S04 报告/台账/阶段交接/最终交付文档；仅为实际失败的必要最小修复才改部署配置/测试，不借机重构业务源码；不修改 V1～V49。
- 禁止：改金额/规则/状态机/权限/RLS/MQ/Redis 语义、编辑已发布迁移、删除失败/跳过记录、伪造 LIVE/IDEA/生产/客户收益、用户 8086/8087 及其数据库、真实外部模型/真实退款/外发、自动 push/merge/amend、破坏性清理隔离卷。
- 隔离环境：PG `audit-r4-preview-pg`（label `r4-isolated`，127.0.0.1:55441，runtime 角色非 owner/super/bypass）；RabbitMQ `freight-audit-s02-mq-rabbitmq-1`（label `s02-isolated`，56796）；Redis `freight-audit-s03c-redis`（label `s03-isolated`，56379）；Compose 独立项目 `freight-audit-s02-d`（8098/55442/56797）与 `freight-audit-s03`（8090/8091/55443/56798/56380）；预览/验收 JVM 8096/8097；所有凭据只读 ignored `work/`，不写入仓库/文档/日志。
- 测试 ID / 断言：FINAL-01～FINAL-06、BASE-01～BASE-10；回归 MQ-01～MQ-29、RD-10～RD-19、MB-01～MB-22 中关键安全/资金/一致性断言；普通账号 14 组浏览器；混合并发至少 3 轮；全量离线 verify。
- 退出门禁：最终构建全量 verify 0F/0E（原跳过项保留并说明）；Fresh/V34 升级 schema/RLS/FK/历史摘要/角色分离；14 组浏览器 exit 0；S02-D 16 场景集群与 S03 两 JVM 16 场景通过；S02-D/S03 Compose 验证通过；混合并发 3 轮原始样本与指标；可观测性/安全/回滚演练证据；台账、最终报告、阶段交接、Git 提交 `docs(upgrade): finalize verified delivery evidence`；完成后停止，不自动 push/merge。
- 实际结果与证据目录：`reports/tech-upgrade/S04/20261218124837/`（执行中逐步归档）。
