# 等总资源复算对照（PERF-EQUAL-20261230）

状态：COMPLETED（独立实验，未提交）。六个trial、180个正式任务全部完成，资源/索引/正确性及清理核验通过；**没有观察到稳定的微服务性能提升，简历不应继续写“等资源下吞吐提升29.1%”**。本次客户端pooled P95微服务高4.81%，三trial中位任务吞吐低1.72%；这也是共享宿主小样本观测，不构成普遍的微服务退化结论。用户授权为隔离性能复测，不是业务优化或V3阶段重新实施；历史性能报告保留，不覆盖原样本。

## 问题与比较对象

旧简历引用 V3-06-C 的 1200 票 W2 实验：客户端端到端 P95 4016.26 → 2707ms、任务吞吐 0.3204 → 0.41355run/s（+29.1%）。旧脚本固定了复算执行进程数，但每 JVM 同设 2GiB 堆，应用总预算不相等；索引/JDBC/执行部署也有差异。因此原数字不能单独证明服务拆分的因果收益。

本次在同一当前源树重新构建，比较“过渡单体本地业务路径”和“四业务服务远程路径”，均保留共同 identity/gateway。两边都独立部署 web/worker，固定一个复算执行进程，排除原实验独立 worker 只在一侧的差异。不是恢复拆分前旧代码，也不把当前 MyBatis 实现与旧 JDBC 历史数字直接同比。

base HEAD：`0f47800b6233944d40c119a921a9d7cdcfbafefb`；分支：`v3/microservices-perf-equal-20261230`。工作区初始干净，业务源码/POM/正式配置/迁移没有更改。离线 `mvnw -B -o package -DskipTests` 成功，应用测试未运行；本批通过真实 HTTP/PG 链路验证定向负载，不宣称完整阶段回归。

硬件/运行版本：Ryzen7 8845HS（8核16线程），Docker Linux VM 16CPU/7.397GiB，Docker29.8.2/WSL2；构建Oracle JDK21.0.11，运行时两边同Temurin21.0.13.1+2，Node24.21.0。源码内容hash `3b95b8cf6f070f26dacac519e3975b254283dc92c523e787a3867b77ec1bd84d`，实验后重算一致；JAR与镜像完整SHA见manifest。

## 资源与方法（正式采样前冻结）

完整冻结方法见 [工作卡](PERF-EQUAL-20261230-work-card.md)。

| 项目 | 两边相同的预算/配置 |
|---|---|
| 应用所有 JVM 合计 | 同一个聚合 cgroup：2 CPU，固定 CPU 8–9，3GiB RAM，无额外 swap |
| JVM 堆上限合计 | 1536MiB；复算 worker 两边均512MiB；其他进程按职责分配 |
| PostgreSQL | 同一 PostgreSQL16 镜像；1 CPU，固定CPU10；768MiB RAM；无额外swap；256MiB shm |
| 数据库设置 | shared_buffers=128MB、work_mem=4MB、max_connections=60；fsync/synchronous_commit/full_page_writes=on |
| 连接预算 | Hikari maximumPoolSize 合计28，minimumIdle=1；worker均12 |
| 查询/驱动设置 | 同 `reWriteBatchedInserts=true&prepareThreshold=0`，同 `SET plan_cache_mode=force_custom_plan` |
| 计算 | 一个执行进程、同500票块/事务/租约/fencing/发布规则；db调度，1000ms调度轮询 |
| 数据 | 每trial新卷/新库，相同4租户×1200票输入、合同与金额；随机账号/资源ID独立；并发1 |
| 顺序 | M/F/F/M/M/F，共每种3个trial；每trial预热5次，正式30任务，每种90样本 |
| 客户端 | 同一Node客户端工作副本，从发送复算请求到观察到COMPLETED；完成轮询50ms |
| 指标 | 每trial与90样本pooled nearest-rank P50/P95；吞吐=30/该trial实际秒数，再取3trial中位数 |
| 正确性 | 每正式任务COMPLETED、1200评估、1200唯一收费修订、expected_total=72576.00，无隐藏失败 |

聚合资源容器只负责给多个独立 JVM 施加共同硬上限；服务间仍用实际 HTTP，数据库为独立容器与卷。所有业务 JVM 处在同一网络命名空间并使用loopback，测试不模拟跨机器网络或独立服务容器的网络开销。此选择是为严格控制应用总预算，不是变更生产 Compose。

内核 `cpu.max`、`memory.max`、`memory.swap.max`、`cpuset.cpus.effective` 和 Docker HostConfig 双重核验。应用应为 `200000 100000`、3221225472、0、8–9；PG应为 `100000 100000`、805306368、0、10。正式轮结束检查OOM事件及数据库正确性。

客户端采用 `performance.now()`，不以HTTP202受理当完成。数据库另用 `started_at-created_at`、`finished_at-started_at`、`finished_at-created_at` 拆分排队/执行/服务端完成耗时。客户端e2e包含身份/代理/提交和最多一个轮询间隔附近的观察误差；不能将执行P50差额当成e2e P95差额。

## 实际结果

正式执行时间2026-12-30 11:58:01～12:24:29 UTC，顺序及全部样本均按冻结方案保留。每种90个唯一run；所有180个任务均COMPLETED、1200评估/1200唯一收费修订/72576.00，0客户端错误、0正确性失败、0 OOM。六轮七项关键性能索引逐项相同，共42项匹配。

| trial | 拓扑 | 正式任务 | 客户端P95(ms) | PG创建至完成P95(ms) | 执行P50(ms) | 排队P50(ms) | 任务吞吐(run/s) |
|---|---|---:|---:|---:|---:|---:|---:|
| 1 | 单体 | 30 | 3083.16 | 2733.10 | 1045.92 | 701.13 | 0.44444 |
| 2 | 四服务 | 30 | 2965.39 | 2326.34 | 931.48 | 792.25 | 0.44473 |
| 3 | 四服务 | 30 | 3046.14 | 2264.26 | 950.72 | 803.32 | 0.45782 |
| 4 | 单体 | 30 | 2747.35 | 2406.36 | 1009.21 | 707.04 | 0.46586 |
| 5 | 单体 | 30 | 2705.29 | 2378.97 | 1003.77 | 714.91 | 0.48179 |
| 6 | 四服务 | 30 | 2842.10 | 2524.62 | 990.77 | 746.32 | 0.46502 |

| 汇总指标 | 单体 | 四服务 | 四服务相对变化 |
|---|---:|---:|---:|
| 90样本pooled客户端端到端P95 | 2820.91ms | 2956.47ms | 耗时增加4.81% |
| 90样本pooled客户端端到端P50 | 2061.37ms | 2097.48ms | 耗时增加约1.75% |
| 三trial任务吞吐中位数 | 0.46586run/s | 0.45782run/s | 降低1.72% |
| 90任务/三trial总测量时间 | 0.46352run/s | 0.45570run/s | 与中位数同方向 |
| 90样本pooled执行P50 | 1022.27ms | 955.52ms | 缩短6.53% |
| 90样本pooled排队P50 | 710.73ms | 787.60ms | 增加约10.82% |
| 90样本pooled PG创建至完成P95 | 2507.38ms | 2326.34ms | 缩短7.22% |
| 应用cgroup生命周期内存峰值范围 | 1112～1135MiB | 1708～1744MiB | 额外多JVM内存成本；均在3072MiB硬上限内 |

内存是cgroup memory.peak，包含启动和文件缓存，不是单纯JVM堆或RSS。PG峰值约672～713MiB，均在768MiB上限内；实际cpu.max/memory.max/swap/cpuset与Docker HostConfig全部匹配，未发生OOM。

配对方向也不稳定：按相邻交错轮配对，微服务客户端P95分别降低3.82%、增加10.88%、增加5.06%；吞吐分别增加0.06%、降低1.72%、降低3.48%。不能只挑第一对，也不能将执行阶段6.53%的缩短改写成整体提速。不同阶段百分位不可直接相加；PG时间戳不含全部请求前后代理/身份/轮询路径开销，本次数据没有对这些因素做独立因果分解。

**结论与简历建议**：该固定总预算、串行1200票复算场景没有稳定的微服务加速；删除旧“P95 4.02→2.71s、吞吐+29.1%”作为架构收益的表述，也不换成“执行P50提升6.53%”来回避整体结果。可写“完成同总资源1200票复算对照及正确性验证”，重点保留独立部署、服务/租户隔离、既有故障隔离与迁移恢复成果。旧14项故障/迁移证据本次未重跑，沿用时须保持原证据范围。

## 诊断、限制与简历口径

- 一次正式样本前的启动失败：Hikari连接初始化SQL通过环境变量绑定时触发sealed错误；改为精确CLI属性后初始化成功。仅修正临时编排，保留 `preflight-failed-hikari-env/` 全部失败证据，无业务源码修改。
- 用户 `freight-audit-v3` 和监控持续运行，未停止、造数或修改。背景CPU/内存与宿主I/O仍可能干扰；固定cpuset/预算和交错次序不能代替专用机器。
- trial1正式采样期间另做过一次只读任务行数和cgroup核验，其他轮主要使用计时前后快照；该轻量探测未用于业务写入，原轮完整保留，亦是不能对几个百分点差异作严格显著性推断的原因之一。
- 每种仅3个trial、90任务，P95是小样本描述统计，不宣称统计显著、生产容量或所有业务性能收益。
- 本次吞吐是单客户端闭环完成速率，包含轮询和客户端开销，不是饱和最大吞吐能力。
- 总资源相同不代表每个服务单独得到相同堆/连接数；多服务的原生内存和进程开销本来就在共同预算内。两条本地/远程业务实现与多库边界也有固有差异，本实验仍不是“只改进程数”的严格单变量实验。
- 本次只覆盖固定W2。在线混合、1/2/4worker、10万票、故障/迁移/浏览器及LIVE均未重跑，不能以本结果重新宣称整个V3-06通过。
- 旧“吞吐+29.1%”不因保留旧报告而自动获得等资源证明。本次没有通过调整负载、放宽阈值或删样本获取提速。

## 证据与接续

- [新证据目录](../../../reports/v3-microservices/PERF-EQUAL-20261230/)：build.log、manifest.json、environment.json、execution.log、每trial客户端/PG样本、cgroup/设置/索引/角色快照、资源与清理记录。
- [临时runner](../../../work/v3-microservices/perf-equal-20261230/run.mjs)、[客户端副本](../../../work/v3-microservices/perf-equal-20261230/bench.mjs)、[统计脚本](../../../work/v3-microservices/perf-equal-20261230/analyze.mjs)。文件均在本机忽略目录，最终摘要记录hash；不宣称这些脚本已进入Git发布。
- [汇总JSON](../../../reports/v3-microservices/PERF-EQUAL-20261230/summary.json)、[逐轮CSV](../../../reports/v3-microservices/PERF-EQUAL-20261230/trials.csv)、[最终核查](../../../reports/v3-microservices/PERF-EQUAL-20261230/postcheck.json)、[249文件哈希清单](../../../reports/v3-microservices/PERF-EQUAL-20261230/evidence-hashes.json)。summary SHA256 `e9c4dacd32ddf8b57fd7d77b4256fe5759b26dcbc12acd1a8c38c640c2e192c0`；哈希清单自身SHA256 `7e681087706745940de80e342d951fbb050bbdfb655fcc11992055f99fe72579`。
- `analyze.mjs`与`postcheck.mjs`实际exit=0；结束时35个原有容器均保留相同ID，原运行容器仍运行且健康；本次标签容器/卷/网络全部清理，六轮cleanup记录齐全；已测源码及JAR hash未变。失败预检查记录及其资源也已归属核对后清理。
- 当前不stage/commit/push，保留4份Markdown改动供审阅。实际接续见 [交接](../handoff/PERF-EQUAL-20261230.md)。当前runner重跑只会接续完成轮，不能冒充新实验；重新采样须使用新的唯一标识/目录。
