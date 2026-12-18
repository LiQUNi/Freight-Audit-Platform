# S03-A 采样与可行性报告

- 批次 / 状态：S03-A / READY_TO_COMMIT（交付后登记真实 SHA 并转 PASSED）
- 授权：用户明确授权完整 S03；本批仅采样与决策，无业务实现。
- base HEAD：`beb968ed3d9b750956138e0bd066278508de9d46`（`main`）；用户已有 `AGENTS.md` 修改与 `v2_plan/`→`docs/v2_plan/` 迁移未提交，全部保护、未暂存。
- 被测 JAR：`7DA00512FB3232D16C8243888C38D02644A3FAE264AFBCE542EC47549200FFC3`；脚本 `scripts/sample-s03a-resources.mjs`。
- 证据：`reports/tech-upgrade/S03-A/20261218112602/`（`summary.md`、`commands.txt`、`performance/s03a-sampling.json`；本机 ignored）。

## 1 统计缓存可行性（决策 NO-GO / NOT_NEEDED）
- 仅可缓存 `storedTotals` 已发布统计 JSON；detail 其余字段为动态数据不可缓存。
- 实测（隔离 PG 真实 1200 热/冷租户与 100k 租户，3 轮 × 60 请求，固定分布，0 错误，响应摘要三轮一致）：
  - 详情 P50/P95/P99：R1 52.34/73.85/78.44 ms，R2 52.75/65.70/69.00 ms，R3 50.68/61.29/65.16 ms；
  - SQL 语句 29.00～29.02 条/请求（含认证/身份/事务语句），`storedTotals` 恰 1 条/请求；SQL 时间占比 1.01%～1.12%（平均 0.238 ms/请求）；
  - `storedTotals` EXPLAIN ANALYZE 0.070/0.101 ms（1200/100k），50 次循环 P50 0.254/0.283 ms；fallback `totals()` 16.273/1098.705 ms（不可缓存）；
  - 资源观测：Hikari maxActive=1、pending=0、池上限 30，进程 CPU 峰值约 14.96%。
- 门槛：P95 降 ≥20% 或相关查询量降 ≥50%。单字段缓存最多消除约 3.4% 语句、约 1.05% SQL 时间，远未达标；按规格不建缓存、不引入缓存依赖、不制造命中率。
- 统计不可变证据：写者仅 `ParcelRelationRepository.completeRun`（relation run 完成事务）与 `AuditBatch`（legacy dataset run）；V23 触发器只保护状态/检查点/token，不保护 `statistics`；真实 runtime 事务 UPDATE statistics 成功（回滚恢复），状态改写被拒。若未来缓存 GO 须另开最小前向迁移工作卡；本次不新增迁移。

## 2 多实例共享配额可行性（决策 GO → S03-C）
- 现有 `DemoQuota` 为单 JVM 内存计数（UTC 日 150 / session 5 / IP 20 / 冷却 5s）；已保护路径为 `AuditApplicationService` 四处与 `ContractExtractionApplicationService.candidate`，覆盖全部 `ModelGateway.generate` 调用者；`DocumentTaskWorker` 不调用模型；身份取自服务器会话与 `getRemoteAddr()`。
- 两独立 JVM（真实进程 8099/8100，同 JAR、runtime 角色、本地确定性 fake gateway）实测：同一普通账号每实例 21 个独立会话 → 各 20 次 200、1 次 400（`今日模型额度已用完`），fake model 实际调用 20+20=40 次，突破 IP 上限 20 两倍；全局 150 亦按实例倍增。
- 决策 GO：S03-C 仅替换已保护路径计数，保持原配额政策/错误语义/模型调用事务外与人工录入；默认 local 保留 DemoQuota，shared 显式启用、Redis 故障 fail-closed，不静默回退每实例额度；不新增企业级额度政策。

## 3 未验与限制
- 合成数据/本机隔离环境，未调用真实模型，不宣称生产容量；`system_cpu_usage=1.0` 为单次采样归一值，如实保留。
- 缓存未做 Redis 试验（门槛前置已不成立），无命中率/冷热缓存数据。
- statistics 数据库级不可变尚未强制，作为未来缓存重启前置风险登记。
- 未触碰用户 8086/8087 实例与数据库；隔离合成租户密码哈希临时替换已在采样结束恢复，隔离库新增少量合成账号/抽取行。
