# P3 Intent：收费事实、合同、批量导入

状态：NOT_STARTED；仅规划，非实施授权。

## 问题和目标

运单并非收费唯一键，历史合同有效期、原始明细与修订、补收/冲销不能被 ORM 重构抹平；batchUpdate/数组必须保持集合语义。

**成功定义：**迁移 audit 复算输入的权威事实、合同及修订写入，保证 P4 的输入闭包与金额依据不变。

## 范围

A ContractRepository、TariffAttachmentRules/Store、BillCandidateRepository、DocumentEventInbox、ParcelImportApplicationService、AuditStore 导入、ParcelRelationRepository 的源事实/合同/收费/调整/导入。

## 前置条件

P2 通过；文档交付与 audit 接收契约、历史合同、复算 input 依赖与 claim guard 当前行为确认。

## 非目标

不调整金额舍入、币种、合同有效日期、收费稳定 ID、数据模型、sourceVersion/占用含义；不改变 P5 准入协议；不让候选成为正式事实。

## 风险和退出

K08、K09、K12。与准入相关的 sourceMutation/claim guard 仍原协议；不能以 P5 后续为借口跳过 F01 竞争。

执行前核对 [全局门禁](../../execution-rules.md)、[原审计路线](../../03-migration-roadmap.md)、[SQL 清单](../../01-jdbc-inventory.md)、[条目归属](../../06-jdbc-allocation.md)、[测试矩阵](../../04-test-and-benchmark.md)、[风险](../../05-risk-register.md)。路径 A/D/F/I/L 对照 00；未列明的类只可经工作卡记录实际调用链及必要性扩大最小修复范围。所有路径/Mapper 名称为计划，不表示已实现。

下一步：[spec](spec.md) → [plan](plan.md)。
