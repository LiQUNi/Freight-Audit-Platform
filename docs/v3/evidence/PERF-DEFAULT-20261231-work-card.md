# PERF-DEFAULT-20261231 工作卡

- 状态：COMPLETED（源码默认修改和离线验证完成，未部署）；用户授权：“能不能直接设置为0.1秒呢，不需要显示启用”，并要求解释上传到审核完成的流程。
- 范围：仅默认 DB 领取间隔改为100ms，保留属性/环境变量覆盖；不更新用户容器，不重新压测，不提交。
- 分支：v3/microservices-perf-equal-20261230；base HEAD：0f47800b6233944d40c119a921a9d7cdcfbafefb。已有 SQL、测试及性能文档改动全部保留；暂存区无改动。
- 入口：Spring 定时调度 → ReconciliationDispatchWorker.poll → 持久化任务领取 → 既有执行链；只改变空闲检查间隔，不改变任务输入、状态、租约/fencing、授权、500票分块或金额语义。
- 白名单：audit-service 与 legacy-host 的 application.properties、ReconciliationDispatchWorker.java；AuditSchedulingWiringTest.java；compose.v3.performance.yml 的说明注释；performance-tuning.md；本工作卡、ledger、对应交接。
- 前置证据：PERF-OPT-20261230 已在100ms显式配置下隔离验证；历史结果和源码哈希不覆盖，当前默认修改单独记录。
- 验证：轻量测试检查无配置时100ms、显式环境覆盖及直接属性覆盖；编译两模块，检查差异与文档链接。无需基础设施，不启动 Docker 或8086/8087，不造数/迁移/部署。
- 风险：空闲轮询上限由约每秒1次增为10次；fixedDelay 从上一次 poll 结束计时，不保证提交后100ms内必然执行。已有显式1000配置仍优先，可显式设回1000回退。
- 退出条件：默认和覆盖测试通过、两模块编译通过、交接说明实际生效条件及未执行项；失败不写通过。
- 执行记录：`mvn -o -pl services/audit-service,legacy-host '-Dtest=AuditSchedulingWiringTest' '-Dsurefire.failIfNoSpecifiedTests=false' test` 成功；两模块编译通过，调度测试5/5通过、0失败/错误/跳过，legacy 未选执行测试。不运行数据库、Docker、服务或新的压测。原有编译弃用警告保留。
- 证据：`reports/v3-microservices/PERF-DEFAULT-20261231/targeted-tests.log`、JUnit XML、5个本批源码/配置/测试的 `source-sha256.json`。源码清单SHA256为 `77f084dc349f5f3be7ca4aeb34396bd395e1eec0da5ee5d21fa7d1c6b6456d1e`，测试日志SHA256为 `5ea7d3e3858dc25df29fec6e2d5dc2ae3db5a3c96e5ffb0bc66ed5b73d2deb9d`。未修改历史实验原始证据或其 tested source hash。
- 交接：[PERF-DEFAULT-20261231](../handoff/PERF-DEFAULT-20261231.md)。未 stage/commit/push/部署；现有镜像不自动改变，新默认需未来重建/更新后生效。
