# 独立迁移工作卡：S03-C 共享配额 UTC 日控制标记（V49）

- 批次 / 授权 / UTC：S03-C 最小追加迁移 / 用户本次明确授权完整 S03，按 `05-redis.md` §4.2“若需要控制标记最小迁移须独立工作卡” / 2026-12-18T11:35Z。
- base HEAD：`ad883fd0bd961418ced8c7fde7b6756c42023575`（`main`；S03-A 已 PASSED）。
- 目的（真实业务缺口）：共享模式 Redis 数据丢失/被清空时，仅凭 Redis 无法区分“当日首次使用”与“当日计数丢失重置”。按 §4.2 需要持久控制标记记录当日 quota epoch：当日已初始化后 Redis 当日 hash 缺失/epoch 不符则 fail-closed 阻断受保护模型调用直到 UTC 换日或可信恢复，不宣称 Redis 计数是计费流水。
- 允许改动文件与对象：新增 `src/main/resources/db/migration/V49__model_quota_day_control.sql`；表 `audit_quota_day(day date primary key, epoch text not null, created_at timestamptz not null default now())`；启用并强制 RLS（仅全局策略 `using (true) with check (true)`，无租户数据）；不新增序列；复用 `RuntimeDatabaseProvisioner` 现有“RLS 表自动授权 runtime”逻辑，不修改授权代码。
- 禁止：修改 V1～V48 已发布迁移；新增业务账本/计费流水/租户或用户列/IP/session/原文；修改任何业务表、金额、权限、RLS 既有策略；删除历史数据；非隔离库执行。
- 兼容与升级验证：新库由 Flyway 全量迁移 + bootstrap 授权；原库升级（隔离库 V48→V49）保留原数据与 runtime 角色权限，bootstrap 后 runtime 可 select/insert `audit_quota_day`，仍为 non-owner/non-superuser/NOBYPASSRLS；回滚仅保留历史数据不编辑 V49（若撤回代码，保留表不影响 local 模式）。
- 测试：真实 PG 新库初始化 + 隔离原库升级；runtime 角色 insert/select/update 权限与 RLS 强制；默认 local 模式不访问表；共享模式并发同日首次调用仅一行/一个 epoch；数据丢失检测与次日新行；无敏感数据。
- 退出门禁：V49 迁移 + 新库/原库升级证据 + 代码与测试通过后随 S03-C 提交；不改写历史迁移。
