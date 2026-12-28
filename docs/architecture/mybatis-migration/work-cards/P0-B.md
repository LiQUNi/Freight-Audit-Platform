# 工作卡 P0-B 决策冻结

- 阶段/批次ID、状态：P0 / P0-B；**PASSED**（2026-12-29，仅台账/决策 Markdown）。
- 用户授权原文/范围：2026-12-29「完整授权mybatis-migration00阶段与01,02阶段开发」；本批只冻结 P0-02 要求的决策与例外，不实施迁移。
- 分支/base HEAD：`v3/mybatis-migration` / 96f9e712549281a960b35e5a1d3af5ff040568db；未提交保护同 P0-A。
- 允许文件：本目录 `decisions.md`、`ledger.md`、`work-cards/**`、`handoff/**`；无源码改动。
- 验收映射：P0-02。
- 冻结结论：见 [decisions](decisions.md)（D-MB-01～05 状态与影响）。
- 基础设施例外白名单（逐 J 条目，来源 [P0-A 复核](../../../reports/v3-microservices/mybatis-migration/P0-A/20261228T162743Z/entries-p1-p2.json)）：

| 保留 JDBC（白名单） | J 条目 | 理由 |
|---|---|---|
| legacy `RuntimeDatabaseGuard.requireRuntimeRole` | J0411 | 启动角色探针，失败即拒绝启动；不属于业务数据访问。 |
| legacy `RuntimeDatabaseProvisioner.grantRuntime` | J0412–J0422 | 管理 DDL/授权，使用 raw Statement 与 quote_literal 白名单；迁入 XML 会引入密码/标识符注入与日志风险。 |
| legacy/audit/dispute `TenantDataSource.initialize` | J0425、J0687、J0791 | 连接代理内部的 RLS 绑定实现；代理保留为过渡兜底。 |
| audit/dispute/document/identity `DatabaseRoleCheck.run` | J0469、J0697、J0794、J0893 | 启动角色探针（super/BYPASSRLS/owner 检查），保留 JDBC。 |

| 迁移到 `TenantContextMapper`（非白名单） | J 条目 | 等价验证 |
|---|---|---|
| legacy `TenantTransactions.execute` | J0426–J0427 | 首业务 SQL 前 set_config(true)；statement/idle timeout 单独语句；T05。 |
| audit `TenantScope.execute`、`TenantTransactions.recovery/execute` | J0688、J0689–J0691 | 同上；recovery 仅系统枚举的 space。 |
| dispute `TenantScope.execute`、`TenantTransactions.setContext` | J0792–J0793 | 同上。 |
| document `TenantScope.system/execute` | J0887–J0888 | 同上；system 租约恢复。 |

- 决策值：D-MB-01～05 见 decisions；性能门槛采用 04 建议值并在 P2 各批实测，未达即回退该批。
- 未授权项：push/merge/tag/release、真实实例部署/回退、legacy 删除、付费模型调用、真实数据变更、用户 8086/8087 与在用库操作。
- 下一动作：P0-C 隔离基线（真实 PG 回归 + 读路径性能基线）。
