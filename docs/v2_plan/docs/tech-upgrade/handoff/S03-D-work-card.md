# S03-D 工作卡（收口、部署与阶段交接）

- 批次 / 授权 / UTC：S03-D / 用户本次明确授权完整 S03，按 `05-redis.md` §6 / 2026-12-18T12:10Z。
- base HEAD / branch / dirty：`9c37030c60628a2a5db94e2fd090851ae8835bc7`（开卡时） / `main` / 用户已有 `AGENTS.md` 修改与 `v2_plan/`→`docs/v2_plan/` 迁移未提交，全部保护不暂存。
- 上一批交接与证据：S03-A PASSED（缓存 NOT_NEEDED）；S03-C PASSED（共享配额实现，162 tests/0F/0E/8S，16 组两 JVM 验收，`reports/tech-upgrade/S03-C/20261218120608/`）。
- 业务入口与当前行为：默认 `MODEL_QUOTA_MODE=local` 保持原 DemoQuota；`shared` 使用 Redis `freight:{modelquota}` Lua + PG `audit_quota_day` 控制标记，fail-closed；无缓存分支/依赖；无企业额度；未改业务状态机/金额/权限/RLS/MQ。
- 允许改动：新增 `compose.s03.yml`、`scripts/verify-s03-compose.mjs`、S03-D 浏览器运行脚本/隔离 harness 允许 S03-D 任务名、README/.env.example S03 配置/运维/备份恢复/回退/限制、阶段交接 `handoff/S03-D-report.md` 与 `handoff/S03.md`、台账；仅测试脚本/文档/部署配置，业务源码不改（除非发现范围内缺陷）。
- 禁止：改 V1～V49、改业务规则/金额/权限/RLS/状态机/未授权产品决策、自动 push/merge/amend、用户 8086/8087、真实外部模型、FLUSHALL、删除隔离数据卷。
- 环境：隔离 PG `audit-r4-preview-pg`（r4-isolated 55441）；隔离 Redis `freight-audit-s03c-redis`（s03-isolated 56379）；隔离 RabbitMQ `freight-audit-s02-mq-rabbitmq-1`（s02-isolated 56796）；预览 8096；Compose 独立项目 `freight-audit-s03`（DB 55443/Rabbit 56798/Redis 56380/web 8090/web2 8091）；fake gateway 18080；所有凭据只在 ignored work/。
- 测试 ID / 断言：RD-19（收口/两 flag 独立/清理/报告/重复运行）、S03-D Compose 启动/故障/回退/备份恢复演练、BASE-03/普通账号浏览器相关流程（14 组沿用 S02-D 套件在最终 JAR 上回归）、无密钥离线回归、全量 verify 复用同源码证据；证据 `reports/tech-upgrade/S03-D/<ts>/`。
- 退出门禁 / 预期 commit：Compose 验证（两 web 容器共享计数、Redis 故障 fail-closed、重启保留、显式 local 回退、卷保留）、浏览器 14/14（或记录失败项与原因）、README/运维/限制完整、阶段交接 `handoff/S03.md`、台账 PASSED 与真实 SHA；commit `docs(redis): close measured resource governance acceptance`；完成后停止，不进入 S04。
- 实际结果（2026-12-18T12:37Z）：新增 `compose.s03.yml`、`scripts/verify-s03-compose.mjs`；发现并修复 `SharedModelQuota.readiness()` 在 Redis 故障后仍返回缓存 ready 的缺陷（改为每次健康检查执行 `checkReady()`，不串行）；浏览器 harness 增加 `S03-D` 任务白名单，修复 `scripts/reconciliation-wait.mjs` 用 `page.waitForFunction(async...)` 未真正等待 Promise 的测试缺陷（改为 `page.evaluate` 轮询）；README/.env.example 增 S03 配置、Compose/故障/回退/备份恢复/限制。最终 JAR `E85CB33A6E92E3ACDCF8CD5FA1108EB53DCF6190FAD3194D714C03FBBD9685F6`；全量 verify 162/0F/0E/8S；两 JVM 16 场景 exit 0；Compose 8 项检查通过；14 组浏览器 exit 0。实现/部署提交 `6dd24249a4c1cea0a181d6575d87779d572c6cf5`；证据 `reports/tech-upgrade/S03-D/20261218123712/`；报告 `handoff/S03-D-report.md`；阶段交接 `handoff/S03.md`。
- 未确认的产品决策、阻塞、下一动作：无未授权产品决策；无阻塞。按用户要求停止，S04 未授权。
