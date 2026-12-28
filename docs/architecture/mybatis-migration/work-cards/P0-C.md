# 工作卡 P0-C 原 JDBC 隔离基线

- 阶段/批次ID、状态：P0 / P0-C；**PASSED（含如实 NOT_RUN 项）**。
- 用户授权原文/范围：2026-12-29「完整授权mybatis-migration00阶段与01,02阶段开发」。
- 分支/base HEAD：`v3/mybatis-migration` / 96f9e71；测试时源码零改动（P0 只读）。
- 允许路径：`reports/v3-microservices/mybatis-migration/P0-C/**`、`work/v3-microservices/mybatis-migration/**`；未改源码/配置/迁移。
- 验收映射：P0-03、P0-04。
- 环境与归属：Testcontainers 临时 PG（`postgres:16-alpine`，测试结束自动删除）；Docker 29.8.2；Java 21.0.11；16 核；测试 JVM maxHeap≈4.1 GB；未操作既有 `audit-v3-03-c-pg` 与用户实例；无模型调用、无真实外发、未读真实凭据。
- 执行结果（证据目录 `reports/v3-microservices/mybatis-migration/P0-C/20261228T162743Z/`）：
  - `.\mvnw.cmd -B clean verify '-Daudit.testcontainers=true'` → exit 0；323 测试，0 失败/0 错误/8 跳过（legacy 206、document 33、identity 14、audit 39、dispute 25、gateway 6）。
  - 沙箱内首次运行失败（Testcontainers 无法连接 Docker），沙箱外同命令通过；记录为环境限制，不改测试预期。
  - `BenchmarkTest`（`-Daudit.performance=true`）→ exit 0；1000/10000/100000 票规则吞吐 60438/99543/146711 行/秒，金额不变量错误 0（`rules.json`）。
- P01–P06：NOT_RUN（协议已冻结，见 decisions D-MB-03；P2 各批同库同 seed 双路径对比后补验）。MQ/Redis 独立故障矩阵不在 P0 范围，未宣称已验。
- 分母冻结：323 测试 / 8 跳过 / 0 失败；源码 blob hash 清单 `P0-A/.../source-blobs.txt`；HEAD 96f9e71。
- 回退：本批未改源码，无回退动作；容器由 Testcontainers 自动清理。
- 下一动作：P1-A（三服务 POM/PersistenceConfiguration 与同连接验证）。
