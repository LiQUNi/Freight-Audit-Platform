# 复算低延迟设置（PERF-OPT-20261230）

状态：隔离复测完成，最终数据见 [报告](../evidence/PERF-OPT-20261230-report.md)。2026-12-31 用户授权将源码默认间隔改为100ms，见 [工作卡](../evidence/PERF-DEFAULT-20261231-work-card.md)；无需额外启用，不表示已更新用户正在使用的实例。

## 设置与适用范围

DB调度模式下，worker通过 `audit.reconciliation.poll-ms` 定期领取已持久化任务。audit-service 和 legacy-host 默认均为100ms；可减少领取空等，但会增加空闲数据库轮询，单worker空闲调用频率上限从约1次/秒提高到约10次/秒。间隔从上次 poll 返回后计算，不保证任务100ms内执行。领取/容量/租约/fencing/后台鉴权/500票块/checkpoint/完整发布规则均保留；Rabbit调度模式不使用此DB轮询设置。

本次固定预算实验中，应用2CPU/3GiB、PG1CPU/768MiB、单复算worker和1200票合成任务，交错比较原JAR+1000ms与新JAR+100ms，每版本90个正式任务。端到端P95从4.571s到3.814s（降低16.6%），任务完成速率提升14.6%，180任务正确性通过。主要改善创建至开始的等待，执行段P50未改善；数字仅限该实验，不等于任意部署的生产容量或微服务相对单体收益。

## Compose可选入口

默认100ms不需要 [可选覆盖文件](../../../compose.v3.performance.yml)。如需用该文件显式调整间隔，可在明确要更新的隔离环境中与基础Compose合并。下列仅为命令参考，本批没有执行对用户实例的启动/更新：

```powershell
docker compose -f compose.v3.yml -f compose.v3.performance.yml --env-file <隔离环境配置文件> up -d --build
```

覆盖文件将 `AUDIT_DISPATCH_POLL_MS` 显式设置为100。可在该隔离env中用 `V3_AUDIT_DISPATCH_POLL_MS=250` 等值覆盖；不要覆盖/提交真实密码或模型密钥。新默认需重新构建JAR/镜像并重启对应实例后生效，已有显式配置优先。

基础Compose与本次web/worker独立JVM聚合cgroup的资源布局不同；覆盖文件不设置CPU/内存，也不能保证与报告相同的耗时。不得将它描述为已验证的等总资源完整Compose部署。

## 独立JVM与回退

独立启动审核worker时不传间隔即可使用100ms；两模块均支持 `AUDIT_DISPATCH_POLL_MS` 环境变量或 `--audit.reconciliation.poll-ms=250` CLI覆盖。进行架构对照时两边须使用相同调度间隔，不能只调快微服务后声称拆分收益。

显式将值设为1000即可恢复旧调度节奏；仅移除覆盖文件会回到新默认100ms。这是配置回退，不回滚已发布业务事实。本批不执行用户实例更新或回退。历史实验对照仍为旧1000ms和显式100ms，此次默认修改没有重新开展压测，不能声称新源码已再次跑过180任务。
