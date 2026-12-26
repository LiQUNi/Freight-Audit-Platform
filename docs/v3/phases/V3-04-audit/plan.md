# V3-04 Plan：核验独立与跨库金融守卫

A→B→C→D→E。B是正式迁库前硬门；不能先搬audit表再处理案件断链。

| 批次 | 实施与范围 | 出口 |
|---|---|---|
| V3-04-A | 从03现状核对合同/收费/复算/统计读写、原Spring Batch与兼容dataset、剩余案件SQL和源触发器；冻结审计/告警/配额归属 | 04-01/02/07/08的真实迁移/依赖清单，需决策项定位 |
| V3-04-B | 在隔离双进程实现FIN准入/源变更保护协议的可恢复最小垂直链路，保留stable行/义务、资格和原角色；先建立并发/失联/响应丢失反例再收敛 | 04-03，ADR已决且反例通过；涉及产品变化先批准；未通过不进C |
| V3-04-C | 创建audit实际服务/DB/迁移，迁正式合同、收费、核验查询和input；接document/identity；剩余案件宿主切受控接口，无跨库凭据 | 04-01/02/05/07/08，金额/角色/跨域引用对照 |
| V3-04-D | 搬迁并复用run/dispatch/outbox/DB或Rabbit执行、worker/recovery/manifest；测试取消、旧执行者、撤权、块边界和版本 | 04-04/05/06，多JVM/真实PG+MQ、原S02故障矩阵保持 |
| V3-04-E | 隔离数据全迁/单写切换/新写后回退、关闭原计算者与扫描；完整回归/浏览器和扩展实验、交接 | 04-09/10及剩余全部断言，剩余宿主只负责争议/核销及页面 |

重点源路径：ParcelRelationImportService/Repository、Ups/Parcel引擎、AuditBatch、ReconciliationDispatchWorker/RabbitTransport/Outbox/Recovery、Contract/Tariff库与Mapper、AuditStore必要兼容方法、CaseRepository来源查询和源事实迁移函数。不得整体整理AuditStore或替换所有HTTP参数。

D中保留db可回退调度，但切模式先核对活动租约/通知，不能两个执行权威。E按validation测1/2/4 worker，结果可能不线性或更慢，照实解释DB/锁/输入清单瓶颈，不通过减样本或删等待来显示提速。
