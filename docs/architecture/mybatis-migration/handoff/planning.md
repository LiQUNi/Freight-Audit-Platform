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
