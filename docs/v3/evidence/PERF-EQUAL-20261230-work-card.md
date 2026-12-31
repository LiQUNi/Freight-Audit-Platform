# PERF-EQUAL-20261230：固定总资源复算对照工作卡

- 状态：COMPLETED（独立实验，未提交）。不重开 V3/MyBatis 实施阶段，不改历史验收结果。
- 用户授权原文：“那你能不能在两边总 CPU、内存和数据库资源相同的情况下重新测一次，看看微服务到底有没有性能提升，这个指标还能不能写进简历？”授权隔离构建、合成负载、测量及证据；不包含业务改造、用户实例操作、提交/push、真实模型调用。
- 分支：`v3/microservices-perf-equal-20261230`；base HEAD `0f47800b6233944d40c119a921a9d7cdcfbafefb`；开工工作区/暂存区干净。现行源码包含历史 V3 后的 MyBatis 迁移，旧 JAR 日期不一致，因此重新离线打包同一源码。
- 路径：正式说明仅本工作卡、`docs/v3/evidence/PERF-EQUAL-20261230-report.md`、`docs/v3/handoff/PERF-EQUAL-20261230.md`、`docs/v3/ledger.md`；临时编排/脚本在 `work/v3-microservices/perf-equal-20261230/`，新证据在 `reports/v3-microservices/PERF-EQUAL-20261230/`。不改源码、POM、正式配置、历史迁移/脚本/失败证据。
- 入口：普通账号注册/企业/合同发布/1200 票输入导入 → gateway → legacy-host → 本地或 audit 内部契约 → DB 调度 → 单复算 worker → 分块事务/正式结果发布 → 客户端状态轮询。
- 不变量：保持 RLS、非 owner 运行账号、权限/审计、输入闭包/租约/fencing、500 票块/checkpoint 原子提交及金额计算；每个样本必须 COMPLETED、1200 评估/1200 唯一收费修订、金额 72576.00。关联 V3-INV-01/02/05/06/07/08/12/15、V3-06-06 的固定资源子断言；不宣称重新完成整个 V3-06。

## 预冻结实验方法（正式样本前冻结）

- 目标：观察固定总预算下当前两种部署方案的 W2 复算差异，不预设微服务应更快；不为获得正向数字改优化、负载或门槛。
- 两边相同应用硬预算：所有运行 JVM 置于同一个 Docker cgroup，合计 2 CPU、3 GiB 内存、3 GiB memory-swap（不额外允许 swap）、CPU 集合 8–9；这是聚合资源限额容器，不代表生产部署形式，服务仍为独立 JVM/HTTP。
- 两边相同 PostgreSQL 16 镜像 ID、1 CPU（CPU 集合 10）、768 MiB 内存/同额 memory-swap、256 MiB shm；相同 shared_buffers=128MB、work_mem=4MB、max_connections=60、持久提交设置。每次 fresh 独立卷、相同数据库迁移和索引集合；服务布局导致的多库及连接分布差异单列。
- 应用堆上限合计 1536 MiB：单体 identity 192 / gateway 128 / host-web 704 / host-worker 512；四服务 identity 192 / gateway 128 / document 192 / dispute 128 / host 192 / audit-web 192 / audit-worker 512。运行时同 JRE、G1、ActiveProcessorCount=2、Xms=64m。资源按应用总额约束，不能将每个 JVM 都赋同额总预算。
- 单体与四服务都使用独立 web/worker、一个复算执行进程，避免 worker 进程隔离作为额外变量。单体保留共同 identity/gateway（与原过渡单体基线含义一致），并非拆分前完整旧应用。
- 总 Hikari 最大连接预算相同 28：单体 identity 4 / host-web 12 / host-worker 12；四服务 identity 4 / document 2 / dispute 2 / host 4 / audit-web 4 / audit-worker 12；minimumIdle=1。两边相同 JDBC `reWriteBatchedInserts=true&prepareThreshold=0`，同调度 poll=1000ms。迁移 owner 进程在正式样本前退出，不占运行预算。
- MQ 模式固定 db，不加载无关 Rabbit/Redis，模型密钥为空；这是复算对照，不冒充 MQ/解析故障实验。
- 顺序冻结 M/F/F/M/M/F（M=过渡单体，F=四服务），共 6 个 fresh trial、每种 3 个 trial。每 trial 相同 4 租户×1200 票输入；客户端并发 1，预热 5 个完整任务（不入样本），正式 30 个任务，合计每拓扑 90 样本。保留所有失败、启动诊断与正式样本，不挑轮。
- 使用现有 `bench-v3.mjs` 的工作副本，只将完成轮询改为 50ms、预热改为5并记录配置；客户端 `performance.now()` 计提交和观察到 COMPLETED 的 e2e。数据库 created_at/started_at/finished_at 独立计 queue/execute/server-completion，避免把 202 受理当完成。
- 统计：每 trial 及各拓扑90样本 pooled 的 nearest-rank P50/P95；吞吐=每 trial 完成数/全轮秒数，比较三 trial 中位数；同时列全部 trial 和同顺序配对差异。不混用 pooled P95 与轮次 P95 的中位数，不能直接与旧 1 秒轮询/Windows JVM 结果作同比。
- 同步记录 cgroup 实际限额、CPU/stat/memory/events/peak、OOM、PG 配置/会话/锁、数据 hash、JAR/镜像/脚本 hash、用户环境背景负载。现有用户 V3/监控正运行，不能擅自停止；交错次序缓解但无法消除共享宿主干扰，结论限本机小样本，不能声明统计显著或普遍架构因果。
- 退出：样本正确性0错误、资源限额经实际检查，两边三 trial 全部保留后报告。无稳定收益即不建议简历写提速；实验无预设性能通过阈值，不修改历史冻结门槛。环境/OOM/资金或权限断言失败则停正式测量、记录阻塞，不降低业务约束。
- 不需要运行全阶段回归或浏览器验收：本批不改业务源码，只重新构建并从真实 HTTP 入口进行定向实验；不将此写作完整阶段通过。
- 用户环境保护：开工已确认 `freight-audit-v3` 与监控运行、`freight-audit-v3-p6f` 停止，均不操作。新资源唯一前缀 `fa-eq-20261230` 和 `audit.scope=perf-equal-20261230`；只操作本次实际创建、标签核实的资源，不清理用户卷。
- 风险/决策：此前 V3-06-06 历史报告未完整证明等总资源；本次单列补证不覆盖旧证据。若无法控制共享宿主噪声或资源限额，不给出归因结论。没有新产品/AUTH/FIN决策。
- Git：不 stage/commit/push；报告和交接留审阅。退出时补实际命令、退出码、构建/证据摘要与资源清理状态。

## 预检查修正（正式样本前）

- 离线 `mvnw -B -o package -DskipTests` 成功；本次跳过应用测试，后续以实际 HTTP/数据库结果验证实验链路。
- 首次 identity migrator 因环境形式 `SPRING_DATASOURCE_HIKARI_CONNECTION_INIT_SQL` 绑定时报连接池 sealed。失败日志保留在 `preflight-failed-hikari-env/`，没有正式性能样本；同配置改为精确 CLI `--spring.datasource.hikari.connection-init-sql=SET plan_cache_mode=force_custom_plan` 后诊断执行 exit=0。仅修正临时 runner 参数传入方式，不改业务代码、预算、负载与统计方法。

## 实际退出记录

- 六trial按冻结顺序完成，正式180/180正确、每拓扑90唯一run、每run1200评估/唯一收费、金额72576.00；0客户端错误/正确性失败/OOM；42项关键索引匹配，六轮应用/PG硬预算一致。
- 客户端90样本pooled P95单体2820.91ms、四服务2956.47ms（增加4.81%）；三trial任务吞吐中位数0.46586/0.45782run/s（四服务降低1.72%）。没有稳定加速，不保留旧简历29.1%收益。分阶段、全部轮次、方法限制见 [报告](PERF-EQUAL-20261230-report.md)。
- 命令：离线package exit0；`node work/v3-microservices/perf-equal-20261230/run.mjs`修正配置后exit0；`analyze.mjs`、`postcheck.mjs`均exit0。首次预检查exit1单列保留，不改成成功。
- tested source hash `3b95b8cf6f070f26dacac519e3975b254283dc92c523e787a3867b77ec1bd84d`；最终源/JAR哈希与manifest一致。249份本地证据SHA清单完整。未运行应用回归/浏览器/其他阶段用例，不宣称重验V3-06。
- 六轮创建资源与预检查资源均清理；35个原容器ID/原运行状态/健康保留，用户卷未操作。无正式源码/POM/配置/迁移/脚本改动，无stage/commit/push。
- 允许的四份Markdown为本工作卡、报告、交接、ledger；纯文档链接/范围/敏感内容与diff检查执行后记于交接。授权终点为提供本次观测与简历建议，不继续优化或扩大压测范围。
