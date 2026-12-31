# 等总资源复测交接：PERF-EQUAL-20261230

- 当前状态：COMPLETED（独立实验，未提交），已到本次授权终点。等总资源下未观察到稳定提速，建议删除旧简历“4.02→2.71s、吞吐+29.1%”架构收益表述。
- 用户授权：两边总CPU/内存/数据库资源相同条件下，重新测量单体与微服务复算性能，判断旧简历指标是否适合保留；无业务改造、用户实例变更或提交/push授权。
- 分支/base HEAD：`v3/microservices-perf-equal-20261230` / `0f47800b6233944d40c119a921a9d7cdcfbafefb`，初始干净。源码/POM/正式配置/历史迁移/原压测脚本未改；仅正式Markdown与忽略目录临时脚本/新证据。
- 方法与退出条件：[工作卡](../evidence/PERF-EQUAL-20261230-work-card.md)；[报告](../evidence/PERF-EQUAL-20261230-report.md)。两边应用合计2CPU/3GiB、PG1CPU/768MiB、堆总额1536MiB、连接池总上限28、同驱动/查询计划参数、同500票块、单worker/串行客户端；M/F/F/M/M/F，5次预热+30样本/trial，每种3trial；客户端50ms完成轮询、PG时间戳拆分。
- 已执行：离线package成功（跳过应用测试）；六个fresh trial按M/F/F/M/M/F顺序全部完成、每种90正式任务；全部180任务PG核对1200评估/1200唯一收费/72576.00正确，42项关键索引匹配，实际cgroup/HostConfig等预算核验通过，0客户端错误/正确性失败/OOM。全部六轮创建资源均经归属检查后清理。
- 最终数值：90样本pooled客户端P95单体2820.91ms、四服务2956.47ms（四服务增加4.81%）；三trial吞吐中位数0.46586/0.45782run/s（四服务低1.72%）。执行P50四服务缩短6.53%，不能代替端到端或吞吐收益；逐轮方向反转，不宣称架构普遍变慢或统计显著。
- 失败：正式采样前一次Hikari环境参数绑定sealed失败，证据完整保留 `preflight-failed-hikari-env/`；仅将临时runner参数改精确CLI属性后初始化成功。无正式样本被丢弃或重选。
- 原始证据：`reports/v3-microservices/PERF-EQUAL-20261230/`，manifest/sourceHash/JAR/imageHash、build.log、environment.json、execution.log、每trial配置/索引/客户端与PG样本/cgroup/cleanup；脚本 `work/v3-microservices/perf-equal-20261230/{run,bench,analyze,postcheck}.mjs`，副本也保存于证据scripts目录。runner最终exit0，完成时间2026-12-30 12:24:29 UTC；analyze/postcheck均exit0，summary/trials.csv/postcheck及249文件哈希清单已生成，无运行中的实验进程。
- tested source hash：`3b95b8cf6f070f26dacac519e3975b254283dc92c523e787a3867b77ec1bd84d`，结束时源/JAR哈希与manifest一致；summary SHA256 `e9c4dacd32ddf8b57fd7d77b4256fe5759b26dcbc12acd1a8c38c640c2e192c0`；哈希清单SHA256 `7e681087706745940de80e342d951fbb050bbdfb655fcc11992055f99fe72579`。
- 用户资源：`freight-audit-v3`及监控正运行，不停止/改写；`freight-audit-v3-p6f`停机资源及其他项目均不操作。实验资源唯一前缀 `fa-eq-20261230-*`，归属标签 `audit.scope=perf-equal-20261230`，只允许清理本次实际创建资源。应用聚合容器的基础镜像可能继承旧Compose标签，不能仅按Compose组名清理。
- 结束核查：35个原容器保留相同ID，原运行容器仍运行且健康，原停机容器未启动；本次标签容器/卷/网络清单均空。六轮cleanup与首次预检查归属清理有记录。没有操作任何用户数据卷。
- 隔离性质：独立JVM共享聚合cgroup/network以硬控总预算，服务间实际HTTP，PG独立容器/新卷；不模拟跨机器网络，不代表正式Compose部署性能。共享宿主背景噪声与样本规模限制必须保留。
- 未执行：完整V3回归/浏览器/1-2-4worker/10万票/故障/迁移复跑/LIVE/付费/真实外发/部署用户实例；未stage/commit/push；历史V3/MyBatis阶段状态不变。
- 文档检查：4份Markdown共110个相对链接存在、`git diff --check`通过、暂存区为空；所检私钥/API-key模式0命中（有限模式检查，不声称全面秘密扫描）。249份证据文件重新计算SHA256，0不匹配。文件范围为ledger与本次报告/工作卡/交接，无源码改动，不为纯文档追加应用测试。
- 下一动作：用户审阅报告并调整简历，优先写独立部署、权限/RLS、正确性和已有故障隔离/迁移恢复证据。若需再次采样、不同预算或并发/大样本实验，另行明确范围并换唯一实验标识，不复用完成轮冒充新样本；当前不继续优化或commit/push。
