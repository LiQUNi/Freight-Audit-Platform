# PERF-DEFAULT-20261231 交接

- 授权：用户要求无需额外启用，直接默认0.1秒，并解释上传到审核完成流程；本批完成源码和离线验证，不部署、不提交、不延伸其他阶段。
- 分支/base/HEAD：v3/microservices-perf-equal-20261230，0f47800b6233944d40c119a921a9d7cdcfbafefb。原有性能SQL及测试/文档改动保留，暂存区为空；未使用 stash/reset/clean。
- 实现：两模块 application.properties 的 AUDIT_DISPATCH_POLL_MS 默认100ms、两 worker 注解后备100ms，保留显式覆盖；增强现有调度测试，更新可选覆盖文件注释和低延迟指南。无 schema/数据/契约/资金/授权逻辑变化。
- 验证：工作卡中 Maven 命令成功，两模块编译通过；AuditSchedulingWiringTest 5项全部通过，涵盖默认、环境覆盖、直接属性优先、调度启用与注解入口。没有运行完整回归、真实组件测试、浏览器或性能重测。源与日志SHA见 [工作卡](../evidence/PERF-DEFAULT-20261231-work-card.md)。`git diff --check` 通过。
- 生效与回退：源码默认需要未来重建JAR/镜像并更新实例才生效；已有显式1000配置优先，不会被默认覆盖。显式设1000可恢复旧节奏，移除可选文件则回到新100ms默认。
- 成本：空闲DB检查上限约10次/秒/worker，fixedDelay并非100ms执行保证；本批没有检查或改变在线容器/资源，不启动引擎，无迁移和数据回退。
- 流程核查：ParcelRelationImportService.preview/confirm → freezeAndDispatch → worker.poll → executeRun 中500票块 → relations.totals → completeRun；缺证据示例为找不到交运记录/收费不明/合同日期未覆盖，汇总读取既有结果而非重复复算。实际收费可能一票多行，1200票不保证1200个结果。先前性能样本计时起于 recalculate 请求，到 COMPLETED，不包括首次上传解析或后续案件核销。
- 下一动作：用户审阅说明；若需更新现有实例，先获得对应部署授权并核对实际显式配置、资源归属。本批没有部署和性能重测授权，不将旧实验当作新默认源码完整回归证据。
