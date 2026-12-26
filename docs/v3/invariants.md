# V3 全局不变量与兼容要求

本文件是各阶段共同的最低要求，继承 [领域不变量 I01～I14](../12-领域模型状态与业务不变量.md) 和 [V2 INV-01～14](../v2_plan/docs/tech-upgrade/01-governance.md) 的业务含义。新编号不覆盖历史编号；具体差异须定位源码与验收后决定，旧历史授权/调度不继承。

| ID | 强制断言 | 验证入口/阶段 |
|---|---|---|
| V3-INV-01 | actor/个人或企业空间来自验证身份，服务/消息/浏览器参数不能扩大权限；平台 ADMIN 不默认拥有客户数据 | SecurityBoundaryTest、TenantDatabaseTest；02/03/06 跨服务反例 |
| V3-INV-02 | 每域 runtime 非 owner/superuser/BYPASSRLS，租户事务与连接池隔离；域内复合 FK/必要 FORCE RLS 保留，跨域引用也验证租户和版本 | 各阶段真实 PG runtime 直连、连接复用/线程切换 |
| V3-INV-03 | 原件、模型原响应、原始收费与修订不覆盖；同运单多收费、补收冲销、外部行身份不丢失 | DocumentTaskTest、BillStatementImportTest、R4CorrectnessTest；逐件 SHA/行摘要 |
| V3-INV-04 | 合同按交运业务日/已发布版本/服务路线币种选择，已发布参数不可变；提取仅候选，人工复核与生效边界不变 | ContractWorkflowTest、ContractTermsTest、ContractEvidenceTest |
| V3-INV-05 | BigDecimal、原版与小包各自单位/时区/精度/舍入口径保留；缺值不当零，跨币种不求总和 | RuleParityTest、ParcelRatingTest、ParcelPricingTest、DomainValuesTest |
| V3-INV-06 | 已发布旧结果在新批完成前可见；失败/取消/中断不发布半批；人工确认不因重算清空 | ReconciliationRunTest、浏览器异步/调整流程 |
| V3-INV-07 | 500票块内结果/checkpoint同事务；执行令牌/租约有效才可提交，旧执行者不可写；输入/合同/实现摘要固定，终态不可复活 | ReconciliationOwnershipTest、真实多进程 kill/重放 |
| V3-INV-08 | 保留 V2 保守源事实互斥：排队/运行依赖的收费、调整、重复复核和合同变更按依赖闭包返回 409，不部分提交；独立输入可并行 | 04-05；原 S02 input-guard 断言 |
| V3-INV-09 | 索赔按稳定收费/义务身份限额，跨批/类别/请求重试不重复占用，已登记不因结案/重算自动释放 | CaseWorkflowTest、04/05 跨域资金竞争 |
| V3-INV-10 | 申诉=认可+驳回+未决；0≤净到账≤认可；唯一流水幂等，冲正关联原记录且至多一次，部分回款不误结案 | RecoveryRepositoryTest、CaseWorkflowTest；并发/重复/重启 |
| V3-INV-11 | 案件/合同状态机、角色、禁止自审、版本冲突、历史 LEGACY 权限与 CNY 新关系限制保持；不顺带扩展币种或多回执政策 | 原域规格状态表、普通多角色浏览器 |
| V3-INV-12 | 业务写入与本域审计同成同败；跨服务事件事务 Outbox/Inbox 原子收敛，事实以 PG 为准 | commit/confirm/ack 故障窗口与 DB 对照 |
| V3-INV-13 | 上传大小/类型/资源预算、原件下载授权、Session CSRF、XSS/CSV 防护、数据脱敏和无密钥人工路径不退化 | FileAcceptanceTest、DocumentProcessTreeTest、安全浏览器 |
| V3-INV-14 | shared 模型配额不因拆进程重置/翻倍，不新增收费政策，故障不自动回落 local；模型外呼非长事务、不伪造 Token/候选/收益 | SharedModelQuotaIntegrationTest、捕获 fake model 请求 |
| V3-INV-15 | 一个业务事实任一时刻只有一个权威写者；迁移保留 ID/关系/版本/行数/同币种金额/原件摘要；不能依赖跨服务库权限 | 数据迁移对账、凭据及数据库权限反证 |
| V3-INV-16 | 超时不是失败定论，重试使用同操作身份；金额准入不依赖陈旧只读投影；补偿只能恢复允许恢复的未完成步骤，不逆写已认可/已到账事实 | 02/04/05 双进程并发及响应丢失 |
| V3-INV-17 | 断网/撤权重验与授权时点必须有明确协议，不用 token TTL 静默放宽旧规则；后台任务保留原请求动作/发起者/空间 | 02/03/04 撤权与提交/发布竞态 |
| V3-INV-18 | 普通用户中文闭环、兼容 API 字段/空值/排序/错误/导出范围继续成立，客户端不读业务库 | API golden 对照、1366/390 浏览器 |

## 历史与证据保护

冻结样本、原三个上游失败检查、历史分母/失败/跳过均保留。历史十万票含库 ≤60s 未达不能用异步提交耗时代替；规则测试不是模型准确率，合成差额不是实际退款。LIVE、IDEA GUI、生产规模与真实承运商通信只按实际证据说明。

发现当前源码和旧规格矛盾，按 AGENTS 冲突流程记录差异，不以其中一份较宽松为由降低底线。新不变量与旧断言映射在工作卡列出；阶段 spec 的验收 ID 是附加要求，不代替全局约束。
