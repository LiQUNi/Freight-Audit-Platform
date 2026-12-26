# V3 规划文档交接

## 授权与实际范围

用户只授权V3文档编写，不改业务代码、不启动开发。根旧Agent文件已被用户删除，本次新建AGENTS.md；docs/v3原为空。未继承历史开发授权。

初始分支main，base HEAD `1167ad08fe886e4fe53e71259d826781867c08b6`，工作区干净。新改动范围只有根AGENTS.md及docs/v3 Markdown；未stage/commit/push，无业务源变更。实际状态以后继 `git status --short --untracked-files=all` 再核实，不将本快照当永久事实。

## 交付内容与关键决定

入口README、roadmap、baseline、architecture、invariants、service-contracts、migration、validation、test-matrix、ledger，7阶段各intent/spec/plan，3份ADR及索引、工作卡/报告/决策/交接模板。

四业务服务目标及文档→身份→核验→争议顺序；身份桥在首个远程服务前明确；金融并发协议在核验跨库前完成。两处OPEN是明确的未来决策门，不是本次漏填通过：AUTH撤权/受信身份，FIN来源变更与索赔占用串行协议。

保留PG原件默认、当前Java/POM锁定版本及现有worker/Outbox/配额能力。计划不要求同时上对象存储/注册中心/配置中心/K8s。历史V3-M*与reports/v3不复用，新证据根reports/v3-microservices。

## 核查和未执行

已读Git/POM/迁移、文档/身份/核验/资金关键调用链、旧业务不变量和V2交接。定位文档候选同事务、原件旧表回落、事务内身份重验、案件收费锁/调整/占用守卫，写入baseline及ADR。

未运行应用构建/测试、Docker/浏览器、任何数据库迁移/造数/模型/外发；未核实在线实例。历史S04结果未重新验收，性能/留出失败、LIVE/GUI限制保留。

文档包DOCS_READY：[可复现检查](../validation.md#7-文档检查) exit 0，42份Markdown、62个阶段验收断言、29个计划小批次，链接/编号/范围/空白issues=0；tracked/staged diff为空。完整记录见ledger，不能解释为阶段通过。所有阶段仍NOT_STARTED。

## 接续动作

先审阅本包。若用户授权文档修订，仍只改文档；若授权文档提交，检查明确文件和敏感信息后本地提交，不启动V3-00。若明确授权V3-00：读取AGENTS/ledger/00三文档→检查Git工作区与用户改动→登记授权→开V3-00-A工作卡→只读盘点和环境归属；不直接创建任何服务。其余阶段全部NOT_STARTED。
