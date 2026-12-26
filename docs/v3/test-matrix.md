# V3 验收索引与既有测试复用

本文件只索引断言与验证方法，**不维护实时执行结果**。精确定义在各阶段spec，全局V3-INV-01～18始终有效；执行状态/证据/提交只在ledger及报告。当前全部V3验收未执行。

| 阶段与断言 | 规格 | 既有测试/脚本线索 | 新增验证重点 |
|---|---|---|---|
| V3-00-01～06 | [00 spec](phases/V3-00-baseline/spec.md) | RuleParity/StatisticsParity/TenantDatabase/ApplicationFlow；S04迁移/恢复/混合脚本 | 当前HEAD/样本/完整调用/表权威/隔离基线与阈值 |
| V3-01-01～08 | [01 spec](phases/V3-01-boundaries/spec.md) | DocumentTask/ContractEvidence/CaseWorkflow/RecoveryRepository；现有Mapper对照 | 本地边界/真实事务不变，AUTH与FIN依赖/硬门 |
| V3-02-01～10 | [02 spec](phases/V3-02-document/spec.md) | DocumentTask/DocumentParser/DocumentProcessTree/TariffRateAttachment/BillStatementImport/DeepSeekGateway/FileAcceptance；r4文档/图片/XLSX/账单脚本 | 独立文档库/身份桥/多worker安全/可靠候选交接/全部模型入口与配额 |
| V3-03-01～09 | [03 spec](phases/V3-03-identity/spec.md) | SecurityBoundary/TenantDatabase/WorkspaceRepository；organizations/security-matrix | 跨服务身份/角色/撤权竞态/旧账号与Session/密码迁移 |
| V3-04-01～10 | [04 spec](phases/V3-04-audit/spec.md) | ReconciliationOwnership/Run/Dispatch*/RabbitHttp/AsyncHttp/Message；RuleParity/ParcelRating；s02d-cluster/input-guard | FIN跨库协议、闭包/源变更/旧执行者/剩余案件宿主、独立扩容 |
| V3-05-01～10 | [05 spec](phases/V3-05-dispute/spec.md) | CaseWorkflow/CaseSearch/CaseReadModelParity/RecoveryRepository；r4-cases/adjustments | 跨服务建案/来源竞争、LEGACY迁移、并发占用/核销、写后回退 |
| V3-06-01～09 | [06 spec](phases/V3-06-delivery/spec.md) | S04全部脚本断言、s03共享额度/Compose及普通账号全链 | 四服务真实部署、fresh/升级/恢复、N/N-1、资源对照与可复现证据 |

## 复用规则

文件/测试线索均需按baseline实际路径再核查，不保证旧脚本适用于多库。保留金额/角色/错误/样本分母，按真实入口改适配而不是删除断言。单库旧测试与同JVM测试不证明跨服务竞态，至少有真实独立进程、运行角色和数据库观测。

每工作卡把本批spec ID映射到具体方法/脚本/输入/DB断言/报告。共用用例允许覆盖多个ID，但报告逐项说明实际证据，不能用“跑过全量”替代关键故障验证。各阶段最后一批核对所有必选ID及全局不变量覆盖，不只看测试数量。
