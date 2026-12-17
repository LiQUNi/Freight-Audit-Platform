# 技术升级执行台账（唯一状态源）

当前：S00 与 S01（MyBatis）已完成并本地提交，S01 阶段 PASSED；S02 及以后未授权、未开发、未运行测试。上传源码锚点仅供比对：8f8753091105ca6db68213b3e232cd079d940c7d；阶段实现起点即该锚点。当前真实 HEAD/分支/工作区：`main`，见执行记录；未跟踪文件仅 `v2_plan/` 提交前的过渡状态。原 R4 状态仍以原 docs/13 第12节为准。

| 批次 | 状态 | Base/实现 commit | 证据索引 | 阻塞/下一步 |
|---|---|---|---|---|
| S00 | PASSED | base `8f87530`；文档 commit 见执行记录 | `reports/tech-upgrade/S00/20261217-053500/`（summary.md、test-results/baseline-verify.log、api/api-baseline.json、db/sql-baseline.log） | 完成；下一步 S01-A0 |
| S01-A0 | PASSED | base `8f87530`；实现 commit `76881ac` | `reports/tech-upgrade/S01-A0/20261217-054500/`（summary.md、dependency-tree.log、verify.log） | 完成 |
| S01-A1 | PASSED | A0 `76881ac`；实现 commit `989caf7` | `reports/tech-upgrade/S01-A1/20261217-061500/`（summary.md、verify.log、api/） | 完成 |
| S01-A2 | PASSED | A1 `989caf7`；实现 commit `312a686` | `reports/tech-upgrade/S01-A2/20261217-083000/`（summary.md、verify.log、browser/） | 完成 |
| S01-B | PASSED | A2 `312a686`；实现 commit `9affad2` | `reports/tech-upgrade/S01-B/20261217-093000/`（summary.md、verify.log、api/、browser/） | 完成 |
| S01-C | PASSED | B `9affad2`；实现 commit 见执行记录 | `reports/tech-upgrade/S01-C/20261217-102000/`（summary.md、verify.log、performance/） | 完成；S01 阶段 PASSED，停止 |
| S01-A2 | NOT_STARTED | — | — | A1 后 |
| S01-B | NOT_STARTED | — | — | A2 后 |
| S01-C | NOT_STARTED | — | — | B 后 |
| S02-A | NOT_STARTED | — | — | S01 收口、另行授权、输入互斥策略确认 |
| S02-B | NOT_STARTED | — | — | A 后 |
| S02-C | NOT_STARTED | — | — | B 后 |
| S02-D | NOT_STARTED | — | — | C 后 |
| S03-A | NOT_STARTED | — | — | S02 收口、另行授权 |
| S03-B | NOT_STARTED | — | — | 缓存 GO |
| S03-C | NOT_STARTED | — | — | 共享额度 GO |
| S03-D | NOT_STARTED | — | — | B/C 收口 |
| S04 | NOT_STARTED | — | — | S03 收口、另行授权 |

## 当前工作卡（开工时从 templates/01 填入，仅一个）

### S01-C · 收口与安全回归（已完成）
- 批次 / 授权 / UTC：S01-C / 用户授权 S00+S01 / 2026-12-17T10:20Z
- base HEAD / branch / dirty：B 提交后工作树 / `main` / 干净
- 上一批：B PASSED（97 项 0F/0E/7S；合同 D01 + 16 项筛选浏览器）
- 业务入口：09 全部 MB 项与 BASE 全量
- 目标：同形查询旧 JDBC/new Mapper 三轮性能对照与 EXPLAIN/SQL 计数；无二级缓存/无写迁移/无生产双读/无 MQ Redis 的最终证据；handoff/S01.md 与证据索引
- 允许改动：仅测试与文档；如性能超阈且确认是本批引入，才做当前查询优化并复测
- 禁止：改业务语义、引入新依赖、降低原门槛
- 退出门禁：全量离线 + 真实普通账号浏览器 + 性能报告；commit `test(mybatis): close mixed persistence acceptance`

### S01-B · 合同版本列表迁移与筛选（已完成）
- 批次 / 授权 / UTC：S01-B / 用户授权 S00+S01 / 2026-12-17T09:20Z
- base HEAD / branch / dirty：A2 提交后工作树 / `main` / 干净
- 上一批：A2 PASSED（96 项 0F/0E/7S；浏览器 18 项）
- 业务入口：`GET /api/tariffs` → `ContractRepository.list`（只读）迁移到 `ContractVersionQueryMapper`；新增 `GET /api/tariffs/search`；`/tariffs` 页面筛选与翻页
- 目标：terms/previous_terms 保持 `::text` 字符串；evidence_reviewed 按当前版本与 terms_snapshot 等值；candidate/previous join 含 space；原排序 `start_date desc,revision_no desc,id`；筛选 carrier/contract/status/effectiveOn（起止日含端，不自动限定 PUBLISHED）；envelope 与分页契约同案件
- 允许改动：`contract/` 读模型与 DTO、`web/TariffController`、`workspace.js` tariffs 页、相关测试
- 禁止：合同写/审核/发布/撤回/附件/document task 迁移；计价选择改成分页结果；改状态机或重叠保护
- 测试 ID：MB-17～MB-20（含双合同、多修订、无 candidate、证据未复核、撤回、边界日期、跨租户、旧接口兼容）
- 退出门禁：定向 + 全量离线 + 合同普通账号浏览器；commit `feat(mybatis): migrate and filter contract version queries`

### S01-A2 · 案件筛选与稳定分页（已完成）
- 批次 / 授权 / UTC：S01-A2 / 用户授权 S00+S01 / 2026-12-17T08:05Z
- base HEAD / branch / dirty：A1 提交后工作树 / `main` / 干净
- 上一批：A1 PASSED（95 项 0F/0E/7S；在线 API 10 端点形状与 S00 全等）
- 业务入口：`GET /api/cases`（保留不变）+ 新增 `GET /api/cases/search`；案件页筛选区
- 目标：status（含旧 DISPUTE_SENT 别名）、空间内 tracking 精确、id 精确、submitted_by/created_by、时间范围（含边界与非法值）、稳定排序 `updated_at desc, id desc`、limit 1/50/200、offset 翻页无重无漏；筛选值经参数绑定且白名单校验；返回 `{rows,total,offset,limit}`
- 允许改动：`dispute/` 查询与 DTO、`web/Cases.java` 新增端点、`workspace.js`/`index.html` 案件页筛选与分页、相关测试
- 禁止：改 `/api/cases` 语义、改金额/状态机/权限、SQL 拼接、引入前端框架
- 测试 ID：MB-12～MB-16（含非法 status/时间、漏页、越权、只读角色）
- 退出门禁：定向 + 全量离线 + 案件普通账号浏览器；commit `feat(mybatis): add case filters and stable pagination`

### S01-A1 · 案件读模型等价迁移（已完成）
- 批次 / 授权 / UTC：S01-A1 / 用户授权 S00+S01 / 2026-12-17T07:05Z
- base HEAD / branch / dirty：A0 之后工作树 / `main` / 无用户改动
- 上一批：A0 PASSED（94 项 0F/0E/7S；JAR `1013BF58…A726`）
- 业务入口：`GET /api/cases`、`GET /api/cases/{id}` → `CaseApplicationService.cases/detail` → `CaseRepository.cases/detail` → 新 `CaseQueryMapper`
- 目标：列表/详情改由 MyBatis 显式 DTO + 显示适配器输出，Map 键/类型/时间/金额/空值/排序与 S00 快照一致；`eligible`、`caseSql` 写路径、`lockCase`、全部状态/权限动作不动
- 允许改动：`dispute/`（新增 mapper、DTO、适配器；`CaseRepository` 仅替换列表/详情读实现）、`src/main/resources/mappers/`、相关测试装配
- 禁止：写路径改 MyBatis、加迁移、改金额/状态/权限、`eligible` 改写、生产双查询
- 测试 ID：MB-07～MB-11（旧 SQL oracle 同数据对照 + 全链路）
- 退出门禁：定向 + 全量离线 + 案件普通账号浏览器；commit `refactor(mybatis): migrate case list and detail read models`

### S01-A0 · 租户安全混合持久层（已完成）
- 批次 / 授权 / UTC：S01-A0 / 用户明确授权 S00+S01 / 2026-12-17T06:20Z
- base HEAD / branch / dirty：`8f87530` / `main` / 仅未跟踪 `v2_plan/`，不 stash/reset
- 上一批交接与证据：S00 `reports/tech-upgrade/S00/20261217-053500/`（93 项 0 失败 0 错误 7 跳过；API/SQL 基线；JAR `D88F3BB6…062D`）
- 业务入口：`CaseRepository.cases/detail`、`ContractRepository.list`（只读）→ MyBatis；写路径、锁、复算、eligible 全部保留 Spring JDBC
- 目标：引入与 Boot 4.1.3 正式兼容的 MyBatis，Mapper 仅 SELECT、无二级缓存、STATEMENT 一级缓存；事务/连接与 `TenantDataSource`+`TenantTransactions` 一致；不新增业务 DataSource、不改迁移
- 允许改动：`pom.xml`、`application.properties`、新的 `MyBatis*Configuration`、测试装配；不迁移业务查询
- 禁止：MQ/Redis、状态机/金额/权限、迁移 V1–V34、`RuntimeDatabaseGuard`、全项目格式化
- 测试 ID：MB-00～MB-06（真实 PG16、runtime role、实际 Bean）
- 退出门禁：定向 + 全量离线 + 相关普通账号浏览器；commit `build(mybatis): configure tenant-safe mixed persistence`


## 验收矩阵状态
09-test-matrix.md 为规格，不写执行状态。每批在报告中逐项记录 ID、PASS/FAIL/BLOCKED/N/A、证据、原因；台账只保存索引及汇总。任何 N/A 必须说明为何不适用，不得用于绕过关键项。

## 历史必须保留的风险/未验项（来源为原文档，不是本次测量）
- R4-06-04 含库单批 10万票/10万收费行 113.8s，≤60s未达。
- 历史 93 离线测试 0失败0错误7跳过；11组普通账号浏览器；29验收28通过。新基线需要核查实测。
- LIVE 30份无授权未执行、IDEA GUI 操作未完成；冻结留出 OCR 3份全字段失败不改标准。
- 历史简历 70,108 请求/P95 266.2ms 需原始报告方可重新核实。

## 追加执行记录（不得覆盖历史）
每条：UTC 时间 / 批次 / 状态变化 / 真实 HEAD / tested tree / 命令与报告路径 / 失败与修复 / 下一条可执行动作。

- 2026-12-17T05:26Z～06:20Z / S00 / NOT_STARTED→PASSED / HEAD `8f87530` / tested tree=HEAD / `mvnw.cmd -B verify -Daudit.testcontainers=true` → 93 tests 0F 0E 7S；`Start-R4Preview.ps1 -Reuse` 8096 健康（JAR `D88F3BB6…062D`，库 `audit_r4_preview`，V34）；浏览器重跑 4 组（案件 R4-04-05、合同 R4-03-05、安全矩阵 R4-02-02、18 页溢出 R4-06-02）全部通过；API 10 端点与只读 EXPLAIN 快照落盘 / 证据 `reports/tech-upgrade/S00/20261217-053500/` / 失败：无；未复测 7 组历史浏览器与 7 项开关跳过按未验保留 / 下一步：S01-A0。
- 2026-12-17T06:20Z～07:05Z / S01-A0 / NOT_STARTED→PASSED / HEAD `0effb24`（源码树 8f87530+A0 diff）/ mybatis-spring-boot 4.1.0（Spring Boot 4.1.0、mybatis 3.5.19、mybatis-spring 4.1.0）；新增 `MyBatisPersistenceConfiguration`、测试探针与 `MyBatisPersistenceTest`（MB-00～06 真实 PG16 通过）；`verify` 94 项 0F/0E/7S；8096 重跑案件浏览器 12 步通过；JAR `1013BF58…A726` / 证据 `reports/tech-upgrade/S01-A0/20261217-054500/` / 失败修复：dataset 唯一键、断言集合、异常未断言、`classpath:` 空目录 → `classpath*:` / 下一步：S01-A1。
- 2026-12-17T07:05Z～08:05Z / S01-A1 / NOT_STARTED→PASSED / HEAD `76881ac` / `CaseQueryMapper`+4 行模型+`CaseRows` 适配器替换列表/详情 JDBC；`CaseReadModelParityTest` 旧 SQL oracle 与 Mapper 同数据逐字段（含键顺序、UUID、Timestamp、BigDecimal、allocations 计数、最新修订）全等；新增 `UuidTypeHandler`（mybatis 3.5.19 无内置 UUID 处理器）；`verify` 95 项 0F/0E/7S；在线 API 10 端点状态与形状与 S00 全等；案件浏览器 12 步通过；JAR `1F14B86C…39C6` / 证据 `reports/tech-upgrade/S01-A1/20261217-061500/` / 下一步：S01-A2。
- 2026-12-17T08:05Z～09:20Z / S01-A2 / NOT_STARTED→PASSED / HEAD `989caf7` / 新增 `/api/cases/search`（envelope、白名单、UTC 日期含端、ILIKE 转义、readSnapshot 同快照、`updated_at desc,id desc`）与案件页中文筛选/分页/深链接；`CaseSearchTest` MB-12～15 真实 PG16；浏览器 18 项（含 XSS、空页、400、旧数组）；R4 案件脚本的全局文本等待收敛到 `*-detail`/`#message`（断言未改）；`verify` 96 项 0F/0E/7S；JAR `B6F9E1F8…C16F` 与运行实例同哈希 / 证据 `reports/tech-upgrade/S01-A2/20261217-083000/` / 下一步：S01-B。
- 2026-12-17T09:20Z～10:20Z / S01-B / NOT_STARTED→PASSED / HEAD `312a686` / `ContractVersionQueryMapper`+`ContractVersionRow`+`ContractRows` 替换 list；新增 `/api/tariffs/search` 与页面筛选/翻页；`ContractReadModelParityTest` 旧 oracle 逐字段全等、effectiveOn 含端点、跨租户与撤权；D01 合同流程与 16 项筛选浏览器通过；线上 22 键及顺序与 S00 相同；`verify` 97 项 0F/0E/7S；JAR `E9484489…FB4B` / 证据 `reports/tech-upgrade/S01-B/20261217-093000/` / 失败修复：publish_check、边界预期、`box()` 括号、种子计数 / 下一步：S01-C。
- 2026-12-17T10:20Z～11:10Z / S01-C / NOT_STARTED→PASSED / HEAD `9affad2` / 新增门控性能对照（5000 案/1000 版本，20 预热+200 样本×3 轮：案件 Mapper p95 39.34/35.80/32.16 vs 旧 39.99/34.42/34.01；合同 12.66/12.09/12.33 vs 199.73 冷离群/11.91/11.73）与 MB-22 只读/无缓存/无双读/无 MQ Redis 检查；`verify` 99 项 0F/0E/8S（性能门控跳过）；4 组浏览器全通过；交接 `handoff/S01.md` / 证据 `reports/tech-upgrade/S01-C/20261217-102000/` / S01 阶段 PASSED，停止开发，等待 S02 授权。
