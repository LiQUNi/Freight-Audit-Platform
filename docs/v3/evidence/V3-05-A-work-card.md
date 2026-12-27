# V3-05-A 工作卡：资金域重核与历史映射冻结

- 阶段/批次ID、状态：V3-05-A，IN_PROGRESS（设计/盘点批，无业务代码改动）。
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“现在授权完整执行 V3-03，V3-04,V3-05阶段开发，全部完成后停止”，并在 V3-04 结束后选定“按现状推进，开始 V3-05-A”。授权含 V3-05 各批次门禁后的**本地提交**；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。前置：V3-04 PASSED（实现 `e49ba84`、文档 `142f37b`/`85be2a6`），FIN 技术协议冻结（[claim-admission](../contracts/claim-admission.md)、ADR-003 §V3-04-B），产品语义仍 OPEN。停点：V3-05-B 之前；V3-06 未授权。
- 分支/base HEAD、已有 staged/unstaged/untracked 保护：分支 `v3/microservices`，base HEAD `85be2a6`，开工时 `git status --short --untracked-files=all` 为空；不 stash/reset/clean，不覆盖用户改动。
- 业务问题、真实入口→调用者→事务/SQL/下游：案件金额权威（确认差额/占用/案件/回执/到账/冲正/余额/旧案映射）仍在过渡单体库，`/api/cases/**`、`/api/recovery/**`、`/cases/**` 页面与队列/工作台只读投影全部落在宿主；同一业务事实由 `CaseRepository`（关系案件）与 `DisputeService`+`RecoveryRepository`（LEGACY 兼容）两条写入路径维护。V3-05-A 需重核两条路径、视图/约束/状态/角色，冻结历史映射与源证据快照口径，并给出与 audit（已拥有收费/评估/run）之间的跨库准入用法。
- 本批输入/输出、状态/错误/超时/幂等语义：输入为 V1～V51 迁移、`legacy-host` dispute/web/ingestion 源码、audit-service V1/V2 迁移与 FIN 内部接口、V3-05 spec/plan/ADR-003/claim-admission/data-ownership。输出为：旧资金域对象与代码清单、状态机/角色/禁止自审与金额规则冻结、历史映射（含快照列）、源证据快照字段与双向对账口径、保守处理清单、05-01/03/07 设计出口。本批不改变任何运行时语义；幂等/超时/错误语义仅记录现状与目标差异。
- 数据 owner、受影响契约版本与消费者：目标 owner=dispute（`confirmed_difference`、`case_allocation`、`dispute_case`、`carrier_decision`、`refund_entry`、`claim_registration`、`legacy_case_mapping`、`recovery_balance`、案件事件审计）；audit 保留收费/评估/已发布 run 与 `source_claim_guard`；消费者=页面（`workspace.js`）、队列/工作台/详情页（`QueueRepository`/`QueueComposer`/`WorkspaceRepository`/`AuditApplicationService`）、`AuditStore.requireCase`、alert/事件流。契约版本：ClaimAdmission/`PublishedAssessmentSnapshot`（1.0，04-B 冻结）、DisputeCommand/SettlementQuery（05 新增）。
- 允许文件（显式清单）：`docs/v3/evidence/V3-05-A-work-card.md`、`docs/v3/evidence/V3-05-A-report.md`、`docs/v3/ledger.md`、`docs/v3/decisions/ADR-003-financial-boundary.md`、`docs/v3/contracts/claim-admission.md`（仅补充实现事实澄清）。排除项：`legacy-host/**`、`services/**`、POM、配置、迁移（V1～V51 与各服务独立迁移）、脚本、测试、部署文件。
- 白名单外必要修复：本批无需修复；如发现仅能靠改代码澄清的事实，记录为后续批次条目而不在本批实施。
- 全局不变量、spec 验收 ID 及实际测试/DB 断言映射：本批服务 V3-05-01（独立构建/DB/迁移设计、runtime 不跨库、旧宿主不再写案件）、V3-05-03（复用 04 准入/来源保护，create/submit 与补收冲销/重算/版本变化竞争，失联不放大额度）、V3-05-07（LEGACY/RELATION 历史案件、旧占用、币种、审计/原件引用迁移一致；无法映射收费身份不凭新 id 重复给额度）的设计部分。对应断言见 [不变量](../invariants.md) V3-INV-08/09/10/16 与 [V3-05 spec](../phases/V3-05-dispute/spec.md)。
- AUTH/FIN 等决策状态、待用户决定项：FIN 技术协议已冻结、产品语义 OPEN（重算减少后更正/重审、结案后新证据、LEGACY 多币种扩展、维护窗口与在线迁移）；AUTH 已由 V3-03 落地，本批复用 identity 目录语义，不新增协议。本批不改变金额政策，遇到需改产品语义的映射一律进“保守处理清单”。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：本批为只读静态盘点，不启动服务/容器/数据库，不读写用户 8086/8087 实例及其库，不读取 `local-runtime/pg-password.txt` 或模型密钥，不产生造数。后续批次隔离资源建议沿用 V3-04 口径（`audit.scope=v5-isolated` 标签、端口 55449/56800 起、结束即删）。
- 基线/失败反例及原始输入：V3-04 的 7 项未覆盖项（E 报告 §7.1）中，⑤隔离数据全迁、⑥停旧计算者/扫描的停用级验证将在 V3-05-D 正面处理；①～④、⑦仍按未覆盖保留。旧路径反例基线：`CaseRepository.create` 同库 `for update` 锁收费行、`DisputeService.submit` 以 `claim_registration` 指纹去重、`recovery_balance` 仅覆盖 `DISPUTE_SENT`。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：A 只产出设计；迁移执行、单写切换、在途案件/占用处理与写后回退分别在 B/D 批次按 [migration](../migration.md) §6 与 V3-05 plan 执行；A 冻结“id 不变、占用不释放、旧案余额与币种精度不变”的前置约束。
- 退出条件、风险、阻塞与恢复动作：退出=旧资金域盘点完成、映射与快照/对账口径冻结、05-01/03/07 设计出口与保守清单成文、纯文档门禁通过并本地提交，然后停在 V3-05-B 之前。风险=快照列引入与旧动态回退读取的差异（须显式记录，不得静默改金额）；两者冲突时停当前分析与文档，按 AGENTS §2.6 提决策。
- 实际执行记录、tested 源/构建/证据 hash（执行后填写）：见 [V3-05-A 报告](V3-05-A-report.md) §10。
- Git 暂存文件清单、门禁、实际 commit 或未提交说明：见 [V3-05-A 报告](V3-05-A-report.md) §11；逐文件 stage，禁 `git add .`/`-A`。
- 下一动作/交接：V3-05-B 创建 `services/dispute-service` 模块/独立迁移，按本批映射与快照列落地同域事务；开工前重读本工作卡、报告与 ledger。
