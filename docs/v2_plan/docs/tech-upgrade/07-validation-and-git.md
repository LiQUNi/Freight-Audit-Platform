# 全阶段验收、证据与 Git 门禁

## 1 每批执行顺序（强制）
1. 读取当前台账和上一批交接，核验 HEAD、用户工作区、授权、环境；填写工作卡，状态 IN_PROGRESS；本批只改允许文件。
2. 先复现基线/新增失败测试，再实现最小变更；每个风险至少有一个能失败的反例。测试不要依赖真实外部模型，除非用户明确授权 LIVE。定向测试不取代完整交付。
3. Maven Wrapper 构建与实际配置测试；真 PG16 runtime role、真 broker/Redis（对应阶段）。记录命令及 exit code；检查 surefire/failsafe XML 中 tests/failures/errors/skipped，关键用例 skipped=0。原无权限 LIVE 等跳过保留理由与分母。不得随意添加 @Disabled、条件跳过、降低断言、扩大 mock。
4. 运行完整离线回归和本批相关普通账号浏览器主流程；不能机械重跑同一构建已有证据，但必须证据对应当前代码/构建。浏览器脚本真实等待终态、记录截图/HTTP/DB 对照，不用截图假装成功。若旧脚本因有意 API 变化更新，保留同等业务断言，记录 diff。
5. 性能/故障报告按下述口径，安全、数据一致性、权限及核心行为为硬门禁。任何关键测试失败不得提交为通过；非关键外部阻塞只能如实记录并停止或用户批准降级，不得标 PASS。
6. 更新 08-ledger、当前批证据和阶段交接（阶段末），原 docs05/HANDOFF/AGENTS 仅追加入口索引；检查 diff/secret、Git commit，核实 SHA 与提交内容；无改动不空提交。阶段结束停在授权边界。

## 2 证据目录与模板
`reports/tech-upgrade/<batch>/<UTC timestamp>/` 下 `summary.md`（templates/02）、`commands.txt`（脱敏）、`test-results/`（XML/日志）、`api/`（请求响应快照）、`db/`（SQL 断言/EXPLAIN/行数与摘要）、`browser/`（截图及路径）、`performance/`（原始采样 CSV/JSON、汇总、seed）、`faults/`（故障前后状态）、`artifacts.sha256`。证据大文件如不宜入 Git，记录实际本地路径/hash、是否可复现及保存策略，不把缺失报告链接当证据。临时工作在 work/tech-upgrade；不要提交原件、真实账单、凭据、完整敏感响应、容器 volume、编译产物、巨大压测原始数据（除原项目已有约定）。所有命令须实际执行后记录，模板不是已通过报告。

性能报告至少记录：source tree/HEAD/diff/JAR SHA，OS/JDK/CPU/RAM/DB/broker/Redis版本，连接池、并发、worker数、缓存状态、文件/数据量与 seed、模型关闭/开启、请求分布、预热、测量时长、样本数、成功/错误/超时、P50/P95/P99、吞吐、DB查询量/CPU/锁等待、每轮值。分位算法与单位固定，错误请求分开统计但报告总错误率；不筛掉慢请求/失败场景。至少3轮，旧新同环境、同数据、同查询形状；异步 submit 与 end-to-end、排队与计算分别记录；缓存冷/热分离。建议性能阈值不是实测。若无法执行10万票等原规模明确写未验，不用小规模代替。

## 3 Git 规则与提交表
实际仓库内检查 `git status --short`、`git diff`、`git diff --cached`、`git rev-parse HEAD`。干净且允许时 `git switch -c upgrade/tech-stack`（已存在则核对并使用，不覆盖/重建）；用户已有分支/修改不得擅自移动、stash、reset、clean、force push。不要 `git add .`；按明确文件清单 stage，`git diff --cached --check` 和 `git diff --cached --stat`，检查无凭据/无无关文件。记录构建对应源树：测试发生于 commit 前，记录 base SHA+源码树/diff hash；提交后 `git show --stat --oneline HEAD`、`git rev-parse HEAD` 确认 staged 与 tested 源码一致；如果有代码改动重新测试。

| 批次 | 推荐 commit message |
|---|---|
| S00 | docs(upgrade): define verified baseline and delivery gates |
| S01-A0 | build(mybatis): configure tenant-safe mixed persistence |
| S01-A1 | refactor(mybatis): migrate case list and detail read models |
| S01-A2 | feat(mybatis): add case filters and stable pagination |
| S01-B | feat(mybatis): migrate and filter contract version queries |
| S01-C | test(mybatis): close mixed persistence acceptance |
| S02-A | fix(reconciliation): guard execution ownership and input consistency |
| S02-B | feat(reconciliation): persist asynchronous dispatch and expose run progress |
| S02-C | feat(mq): publish durable reconciliation dispatch through outbox |
| S02-D | test(mq): verify redelivery leases and workload isolation |
| S03-A | docs(redis): record cache and shared quota feasibility |
| S03-B | feat(redis): cache immutable published run summaries |
| S03-C | feat(redis): enforce shared model call quotas |
| S03-D | docs(redis): close measured resource governance acceptance |
| S04 | docs(upgrade): finalize verified delivery evidence |

A0+A1 合并仅当台账预先说明独立验收不可行，不能为了省测试任意合并。提交前门禁 PASS/READY_TO_COMMIT；在该提交中的文档记 base/tested tree、证据与待回填提交引用，提交后实际 SHA 写入台账/交接，可使用下一次纯文档提交（记录前一实现提交 SHA；文档提交自身 SHA 不在自身内容中循环回填）或本地交接记录；不得 amend 造成已引用 SHA 失效。阶段收尾确保工作区无未登记修改，最后一个纯文档 commit 不需要重跑未变化源码的全量测试。默认仅本地 commit，不 push、不 merge、不 tag release，不把用户原改动顺带提交。失败批次不提交为完成，可按用户要求单独 WIP 分支保存，明确未验收且不能成为下阶段基线。

## 4 完成状态定义
NOT_STARTED / IN_PROGRESS / BLOCKED / READY_TO_COMMIT / PASSED / NOT_NEEDED（仅条件性技术，有 ADR） / REJECTED（试验失败且已清理）；阶段 PASSED 需所有必选批次 PASSED，条件批次有通过或正式不做决策，测试矩阵关键项通过，证据齐全，交接存在，提交可核验。外部阻塞或未验证不等于通过。恢复时只从台账找当前批，查上一交接与真实 HEAD，不重新执行所有历史计划。
