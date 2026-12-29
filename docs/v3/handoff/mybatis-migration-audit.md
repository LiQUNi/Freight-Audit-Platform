# MyBatis 迁移前置审计交接

- 授权：仅本次源码审计、只读检查及 Markdown；V3-06 已到历史授权终点，本次不启动实施，不是新 V3 PASSED。
- 分支/base HEAD：main / 96f9e712549281a960b35e5a1d3af5ff040568db；开工工作区、暂存区干净，源码和配置未改。
- 改动：docs/architecture/mybatis-migration/00～05 六个新 Markdown、ledger 本次独立记录和此交接；未 stage/commit/push。
- 已完成：源文件静态扫描、SQL 调用去重，923 个编号及源码行匹配（静态，运行可达性待核）；关键事务/并发/跨服务链路人工核阅，设计与验收矩阵、风险清单。
- 未做：没有编译、运行应用、真实 PG/MQ/Redis、模型、性能测试或迁移；所有新增验收 NOT_RUN。历史结果不冒用，不改 V3 状态。
- 证据：git ls-files/grep/status/diff 和 Node 源码静态分析，清单 01 为可追溯证据；rg 不可用，python shim 不可执行，使用 Git/Node。
- 决策：框架底层 JDBC/管理 DDL 白名单、legacy-host 默认保留兼容而非删除、性能门槛需确认；RLS、资金、复算与跨服务契约不变。
- 环境/回退：未触碰用户 8086/8087、任何库/容器/队列/卷；无迁移/真实外发、无收费调用。回退仅删除本次独立 Markdown 或恢复其文档 diff，不涉及数据。
- 下一步：等待用户明确授权 M00，按 03 工作卡确认范围后获取同源隔离 baseline，逐批验证；无权执行 M01+。

入口：[00-current-state](../../architecture/mybatis-migration/00-current-state.md)。
