# S02-A 计算读写闭包与协调协议

本文件记录实际源码范围和验收设计，不替代 08-ledger 的实时状态或报告 PASS。用户已明确批准保守互斥方案，未采用运行时改读完整版本快照的备选方案。

|计算读取|实际依赖|实际写入口与保护键|
|---|---|---|
|`ratingPage`|输入内交运修订、尺寸/重量/状态、已绑定 tariff ID，按 shipment ID 分块|CSV/XLSX `confirm→insertWarehouse/flushWarehouse→batchShipmentRevisions`；账单候选 `confirm→copyShipmentRevisions`；输入 I 键保护既有输入集合|
|`ratingTariffs`、`versions`、`inputDigest`|绑定条款和同合同当前已发布版本集合；不以当前日期改选合同|`ContractRepository.publish/withdraw`；合同 C 键。草稿、证据、附件不参与正式计算，原条款/已发布内容不可变守门保留|
|`obligationChargesPage/obligationSql`|当前输入收费身份 + 同运单各原收费的最新修订，来源金额、币种、费目、创建时序、账单/行号|`flushBills/importBillRow→chargeRevision/reviseRevision/batchChargeRevisions`；运单 S 与稳定收费 B 键。CSV、XLSX、图片/PDF账单、账单表候选确认共用这些真实写者|
|`input_charge`|当前输入明确绑定的收费修订|单行/批量 inputCharge 写入及删除/更新，由输入 I 键保护；原修订仍保留|
|`adjustmentsForShipments/adjustmentSql`|调整状态、版本、来源/目标修订、有符号来源金额；未分配运单时按承运商+账单号+行号寻找 proposed 原收费|补收/冲销导入、`confirmAdjustment/rejectAdjustment`、收费更正推进 pending source revision；来源/目标 B 键及引用的 B 键，包含尚未知运单的引用。不能仅按 a.shipment_id 加锁|
|`duplicateReviews`|稳定收费行与 canonical 行的确认/排除结论、版本|`reviewDuplicate→insertDuplicateReview`；双方 B 键。金额修订不另造重复确认|
|`totals/usedContractIds/resultDigest`|已提交分块结果和上述源事实|结果写入不迁移，仍为 JDBC 同事务；最终检查 token/owner/有效 lease、清单摘要、offset/total 与实际输入票数，完成、统计、发布指针、完成事件及告警解除同事务|

源码检查包含所有 `tariff_version/parcel_shipment_revision/charge_revision/charge_adjustment/charge_duplicate_review/input_charge` 引用；`ParcelImportApplicationService` 的旧计价路径只读 tariff，`TariffRateAttachmentRepository` 写附件而不回写正式条款，`AuditStore` 不成为新关系源事实写者。未扩展 InvoiceExtraction、文档任务状态机、规则公式或旧案件资金链。

资源标识为租户内输入 I、运单 S、合同族 C、承运商/账单/外部行号的规范 JSON 元组 B。JSON 元组避免分隔符歧义；数据库协调行使用 `(space,resource_key)` 主键和 FORCE RLS，不以消息或 HTTP 参数授权。新 metadata 表不授 runtime 直接 DML；固定 search_path 的受限函数只锁本租户资源，不返回业务内容。限定租户的源事实 yes/no 守门函数避免给合同最小角色新增 audit_run SELECT 权限。

计算任务持久化清单版本、完整依赖身份/修订和摘要；金额、原文、原文件不会复制到调度消息。捕获时先读取候选资源与摘要，有序获取短事务 tuple locks，再重读核对；竞争失败则整体 409/重试，不提交旧摘要。源事实 statement trigger 对同一资源协议先协调，再用当前租户检查 QUEUED/RUNNING 清单；即便修改语句已执行，也与该用户事务整体回滚。500ms 锁等待/nowait 限制避免跨多语句锁等待环；连接和行锁不会持有到整个批次结束。

导入需要 run ID 保存未匹配收费评估，因此新 run 可在同一未提交导入事务内先创建，但必须在所有收费/调整写完后、业务事务提交前冻结清单。两个创建调用链均已接入：`ParcelRelationImportService.confirm`、`BillCandidateImportService.confirm`。后台/同步执行统一在冻结之后进入；旧缺清单、旧实现或依赖改变不在原检查点上自动补清单。

run/input 创建、claim、分块、完成遵循 input→run 顺序；过期恢复只锁过期且可用的 run，不修改输入发布指针。每次执行有独立 owner/token/线程局部费率上下文，失去执行权不能提交、确认取消、标失败或解除告警。用户身份从已验证上下文及持久请求记录恢复，按 IMPORT/BILL_CONFIRM/RECALCULATE/ADJUST/DUPLICATE/RESUME 原动作核验角色；系统撤权诊断只更新指定仍属该执行者的任务状态和审计，不伪造用户会话。

V35 在真实隔离库应用后固定，清单查询的 JIT 启动退化通过 V36 前向修复，仅设置函数局部 jit=off；不降低安全检查、金额断言、普通账号等待门槛或修改全局数据库设置。完整阶段性能收益仍必须在 S02-D 同口径实测，单个 EXPLAIN 诊断不构成收益承诺。

验收映射及待验证内容只看 08-ledger 与实际批次报告；当前不能凭本设计文字宣称 MQ 全矩阵完成。

V37 将清单函数内部时区固定 UTC，防止 timestamptz 转为 JSON 时继承不同 JVM/数据库会话时区导致同一事实摘要不同；函数退出后恢复调用方时区。真实 UTC/Los_Angeles 会话先失败后通过，未改业务交运日期或合同生效语义。实现版本为 chunked-3，旧实现 checkpoint 明确拒绝，不重写旧清单。启动恢复调用闭包还包括 AuditBatch.recoverOrphans，必须排除 input_revision_id 非空的关系任务，由租约恢复器统一处理。
