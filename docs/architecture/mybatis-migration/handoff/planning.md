# MyBatis 阶段化规划交接（2026-12-29）

- 用户授权：在项目 docs 下生成所建议的七阶段方案，限 Markdown；未授权 P0 基线运行、P1–P6 实施、Git commit、push、真实部署和数据变化。
- 分支/base：main / 96f9e712549281a960b35e5a1d3af5ff040568db；暂存区空。开工已存在 docs/v3/ledger.md 修改、docs/v3/handoff/mybatis-migration-audit.md 与六份原审计未跟踪文件，全部保留。
- 本次新增：README、execution-rules、decisions、ledger、06-jdbc-allocation、handoff 本文，P0–P6 21 份 intent/spec/plan；03 补阶段对照说明，V3 ledger 增独立文档记录。无其他业务路径改动。
- 工作结果：采用 7 个阶段、29 个计划小批次；原 923 个 J ID 逐项唯一规划归属，不代表已经迁移或确认运行可达性。当前阶段与所有批次 NOT_STARTED，原 V3 PASSED 状态不变。
- 命令：git status --short/branch/rev-parse/diff/ls-files，Node 只读源审计与生成 Markdown，再校验编号/链接、条目归属、源文件与 diff；未启动应用/DB/MQ/Redis、未运行测试/性能或修改业务。
- 待决定：[decisions](../decisions.md)，主要是基础设施例外、legacy 范围、性能门槛及实施分支/隔离资源。P0 需按实际源树验证基线并保留失败；不能跳到 P1。
- 环境/数据：未启动或操作任何容器、端口、数据库、队列/卷；用户 8086/8087 不触碰。未读取模型密钥或真实凭据。
- Git：未 stage、commit、push、merge、部署。后续授权才按 [执行门禁](../execution-rules.md) 开工作卡，记录实际源码/证据/提交 SHA。
- 下一动作：等待明确“执行 P0”授权，先读 [README](../README.md) / [ledger](../ledger.md) / P0 intent/spec/plan 并核实前置范围。


- 文档核查：21/21 阶段文件、29/29 批次、923/923 J ID，plan 与 06 重复/缺失/不一致均 0；本地 Markdown 链接无缺失；git diff --check 通过。只证明文档一致性，不证明运行时正确性。

## P0–P6 实施交接（2026-12-29 收口）

- 用户授权：2026-12-29「授权 P6 阶段开发」（含门禁后逐文件本地提交）；同日用户选择「收口 P6 并交接」。**未**授权 push/merge/tag/release、真实实例部署、真实外发、付费模型、用户 8086/8087 与在用库操作。
- 分支/HEAD：`v3/mybatis-migration`；P6 本地提交 P6-A `b8bdc7c`、P6-B `63bf616`、P6-C `c558ce5`、P6-D `cdc857d`、P6-E 见下一次文档提交补录。base 为 P5 出口 commit。
- 交付结果：全部 923 个 J ID 归属批次的业务读写已由各服务自有 MyBatis Mapper 承担；legacy-host Mapper 402 条语句短名全局唯一；audit-service 258 条（240 唯一，15 个跨命名空间同名属 P2–P5 既有约定，本批未加重名）。业务类 JDBC 命中 0，仅余白名单（`RuntimeDatabaseGuard`、`RuntimeDatabaseProvisioner`、legacy+audit+dispute 的 `TenantDataSource`、四服务 `DatabaseRoleCheck`、MyBatis 工厂配置与 8 个 JDBC 类型处理器、`AuditBatchMapper` 注释）。
- 回归：根 reactor `.\mvnw.cmd -B -o clean verify "-Daudit.testcontainers=true"` → 7/7 SUCCESS，合计 425 运行 / 0 失败 / 0 错误 / 12 跳过（legacy-host 216/8、document 43/1、identity 23/0、audit 89/2、dispute 48/1、gateway 6/0）；相对 P5 出口仅 legacy-host +9（P6 新增定向测试），零回归。证据 `reports/v3-microservices/mybatis-migration/P6-E/20261229T103208Z/`（reports/work 不入 Git）。
- 未验项（如实登记，不标通过）：spec P6-04 的「真实普通账号浏览器复验」未执行——需启动隔离实例，属真实环境动作；P6 未改 HTTP 契约/页面/授权语义，P2/P3/P5 出口的普通账号浏览器证据对应同一契约。
- 关键语义保持：金额 BigDecimal/两位小数、差额临时占用与核销余额、分权禁止自审、版本 CAS、`for update`/`skip locked`/`returning`、500 票分块与 checkpoint 原子提交、租约/fencing、RLS 与同租户复合关联、RabbitMQ outbox 幂等、Redis 配额 fail-closed 均未放宽；无表结构/迁移/RLS/函数/HTTP 契约变更。
- Git 与保护文件：仅逐文件 stage 本批允许文件；`docs/v3/ledger.md`（用户修改）与 `docs/v3/handoff/*`（未跟踪）全程未暂存、未清理、未覆盖。
- 回退：P6 无 schema/数据变更，可回退到任一前序同源已测 commit；回退后需按该 commit 的证据重跑受影响模块。
- 下一动作：等待用户就“真实实例/浏览器复验”“是否 push/合并”“是否新建后续阶段（仓库无 P7，roadmap 仅 P0–P6）”给出明确授权。
