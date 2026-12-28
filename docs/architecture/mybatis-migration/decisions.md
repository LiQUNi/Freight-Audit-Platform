# 待确认决策（P0-B 冻结结果）

2026-12-29 用户「完整授权mybatis-migration00阶段与01,02阶段开发」。P0-B 依据本次授权，把下列建议值冻结为本阶段实施决策；仍不属于本阶段的授权（真实部署、push、legacy 退役、付费模型）保持未授权。P1 及之后不得再以「决策未定」跳过同连接/RLS/性能门槛验证。

| 决策 | 结论（2026-12-29） | 依据与影响 | 状态 |
|---|---|---|---|
| D-MB-01 目标与基础设施例外 | 采用建议：业务 SQL 零直接 JDBC；保留 driver、DataSource/池、Spring 事务管理器、Batch metadata、Flyway、必要 TypeHandler/低层代理、安全 bootstrap、非业务探针。逐文件白名单见 [P0-B 工作卡](work-cards/P0-B.md)：J0411、J0412–J0422、J0425、J0687、J0791、J0469、J0697、J0794、J0893 共 19 条保留 JDBC；J0426–J0427、J0688–J0691、J0792–J0793、J0887–J0888 共 10 条 scope 语句迁 `TenantContextMapper` 并做等价验证（P1-04）。 | MyBatis 底层仍是 JDBC；角色 DDL/密码日志/RLS 代理不适合业务 Mapper。 | 已确认 |
| D-MB-02 legacy-host 范围 | 默认保留并迁移仍需保留的业务访问（P6），本阶段不删旧路径、不复活旧写者；退役需 P6 前的独立授权。 | V3-06 交接：默认远端 owner，旧写路径未实际裁撤；`audit.remote.enabled=true`、`dispute.remote.enabled=true` 已核对。 | 已确认（退役仍 OPEN） |
| D-MB-03 性能门槛 | 采用 04 建议值：chunk p95 ≤1.10x、p99 ≤1.15x；端到端吞吐 ≥95%；连接持有 p95 ≤1.10x；无 N+1；批量 rows/s ≥95%；业务/安全/资金断言零失败。测量协议：同一隔离 PG、同 seed/连接池/驱动，交替执行原 JDBC SQL 与新 Mapper statement，每路径 ≥2000 样本、nearest-rank 分位；正确性失败优先于性能。 | 未实测前不宣称等价；未达记录并回退当前批。 | 已确认（数值未实测） |
| D-MB-04 技术细节 | 锁定 mybatis 3.5.19 / mybatis-spring 4.1.0 / mybatis-spring-boot-starter 4.1.0（本机离线依赖树 BUILD SUCCESS）；SIMPLE + 集合 SQL 优先；BATCH 仅在实测必要时单独验证；`affectData`（3.5.12+）可用；沿用 STATEMENT local cache、禁二级缓存、UuidTypeHandler(OTHER)、默认 30s。 | 不升级框架、不改数据库。 | 已确认 |
| D-MB-05 分支、隔离资源、提交 | 分支 `v3/mybatis-migration`（自 main 96f9e71 新建）；隔离资源用 Testcontainers 临时 PG（用完自动删除），不操作既有 `audit-v3-03-c-pg` 与用户 8086/8087；本地提交按阶段门禁，不 push/部署。 | AGENTS §5/§6。 | 已确认 |

已生效的仍是 AGENTS、V3 不变量/契约/验证规范与现有 ADR；本次冻结不修改任何 V3 业务语义。
