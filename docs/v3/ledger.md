# V3 唯一执行台账

## 1. 授权与规划初始状态

用户当前授权：结合现有代码/文档编写根AGENTS.md、docs/v3下roadmap、各阶段intent/spec/plan及必要配套。**只改文档，不改业务代码、不启动开发。** 没有V3实施阶段、commit、push、merge、部署或收费调用授权。

规划核查base：`main` / `1167ad08fe886e4fe53e71259d826781867c08b6`，初始工作区干净。新增文件为根AGENTS.md与本包Markdown，实际清单以 `git status --short --untracked-files=all` 为准。当前未提交，无V3实现commit。不得因本台账或root规范写成而启动00。

文档包状态：**DOCS_READY**，本轮文档完整性及一致性检查通过；仅表示规划文档可审阅，不通过任何实施阶段。文档包不是V3-00工作卡。

## 2. 阶段与固定小批次

| 阶段 | 小批次顺序 | 授权 | 实施状态 | 验收/证据/实际commit |
|---|---|---|---|---|
| V3-00 | A→B→C→D | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |
| V3-01 | A→B→C→D | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |
| V3-02 | A→B→C→D | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |
| V3-03 | A→B→C→D | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |
| V3-04 | A→B→C→D→E | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |
| V3-05 | A→B→C→D | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |
| V3-06 | A→B→C→D | 未授权 | NOT_STARTED | 未执行 / 无 / 无 |

当前实施批次：无。每次授权追加原文范围/来源、前置、有效阶段与允许提交范围，再按模板开工作卡。一个批次跨会话保留同ID；不得引用历史授权代替。

## 3. 当前决策与风险

- AUTH OPEN：首个document远程调用前需完成受信上下文与撤权协议；01-C设计、02-B落实。
- FIN OPEN：audit与剩余案件跨库前必须完成来源保护/索赔准入并发协议；01-C分析、04-B反例与决策硬门。
- 各阶段维护窗口、在途任务和新写后回退需具体方案与相应授权；默认PG原件，不强上对象存储。
- 历史同名V3与reports/v3不重用；当前reports/fixtures/work被忽略，需提供可发布合成复现与脱敏证据摘要。
- V2报告为历史结果，本轮未复跑；历史性能/留出失败、LIVE/GUI限制保留。

## 4. 本轮实际执行与未执行

已执行：只读Git状态/HEAD/文件清单，读取POM/迁移与关键源码、历史业务规格和V2交接；使用architecture-review方法核查业务/数据边界；编写V3文档。java-migration技能经阅读确认是JDK升级方法，本任务不升级JDK，不采用其代码修改步骤。

规划期定位：DocumentTaskWorker任务完成与候选创建同事务；SourceDocuments跨旧表字节回落；TenantTransactions事务内身份重验；CaseRepository来源JOIN/收费行锁/待调整检查/差额确认及allocationLimit。对应记录在baseline和ADR。

未执行：应用编译/测试/性能/浏览器、Docker启动、数据库读写迁移、真实模型、真实外发、Git stage/commit/push。未检查运行实例在线状态。

文档检查记录：

| 实际检查 | 命令/执行方式 | 结果 |
|---|---|---|
| 第一轮链接/断言/阶段检查 | PowerShell内存遍历AGENTS.md及docs/v3 Markdown，检查相对链接、结尾/空白、阶段三文档、spec ID唯一性/引用、小批次存在性 | exit 0；42文件、7阶段、62断言、29计划批次，issues=0 |
| 可复现规划检查 | 执行 [validation第7节](validation.md#7-文档检查) 的完整PowerShell代码块；只读本地文件/Git | exit 0；`{"files":42,"assertions":62,"batches":29,"issues":0}` |
| 范围/暂存/旧源保护 | `git status --short --untracked-files=all`、`git diff --name-only`、`git diff --cached --name-only`、`git diff --check`，及检查块内的diff --quiet | 仅42个新增Markdown；tracked/staged diff为空；check exit 0；未stage/commit |
| 人工一致性复核 | 对照源码检查文档候选事务、旧原件回落、身份事务重验、收费行锁与金额；对照AGENTS/roadmap/spec/plan/ADR复核授权与停点 | AUTH在02远程前、FIN在04跨库前；单写/新写后回退/Git及skills冲突规则一致；历史结果未改写 |

一次提取检查代码块的工具编排因字符串引用在执行前失败，未运行shell、未写文件；修正引用后的可复现检查exit 0。上述均为文档检查，不是业务验收，也没有启动任何实施批次。

## 5. 证据、提交与下一动作

文档包正式交接：[规划交接](handoff/planning.md)。后续运行证据根为 `reports/v3-microservices/`，Git内小摘要为 `docs/v3/evidence/`（执行后按需创建）；当前没有V3运行证据。

下一动作：审阅文档。只有用户明确授权V3-00后，后继Agent才核查当前HEAD/工作区→登记授权→创建V3-00-A工作卡→只读盘点与环境归属；不得直接创建服务。若仅授权文档修改/本地文档提交，继续保持所有实施阶段NOT_STARTED。

## 6. 后续追加记录格式

每批追加：授权、阶段/批次、base/分支、工作卡、允许文件、完成行为、未完成行为、实际命令/exit/分母/证据/hash、spec ID、ADR、tested source/产物、实际commit（无则明确）、状态、交接及下一条动作。旧记录保留历史，不将失败重写为通过。
