# V3-05 Plan：资金域整体迁移与单体收口

A→B→C→D。先迁同一资金事务边界，再切业务入口；不能分开搬case/allocation/refund后靠消息拼一致性。

| 批次 | 实施及范围 | 出口 |
|---|---|---|
| V3-05-A | 重核FIN协议、CaseRepository/RecoveryRepository及旧DisputeService、视图/约束/状态/角色；冻结历史映射与源证据快照和双向数据对账 | 05-01/03/07设计；旧政策不变，未解决映射保守处理 |
| V3-05-B | 创建dispute实际模块/DB/迁移，将差额确认、allocation、case、decision/refund/reversal与审计做同域事务；接identity及audit金融协议 | 05-01～07核心；双JVM并发建案/回款/冲正、旧请求超时重试与崩溃 |
| V3-05-C | 切Controller/页面/Mapper查询、函件/证据和LEGACY核销接口；事件inbox/outbox与查询投影、兼容错误/下载；协调剩余模型调用额度 | 05-04/05/07/08；普通LOGISTICS/REVIEWER/CASHIER/VIEWER与个人空间全链 |
| V3-05-D | 隔离迁移与新写后回退、停剩余单体领域写者/扫描/凭据；完整回归/故障/版本兼容，收口四服务并交接 | 05-09/10及所有断言；旧库只读保留边界明确 |

重点允许路径：dispute全链实际调用、Cases/RecoveryController/页面、CaseQueryMapper及SQL、AuditStore/DisputeService必要LEGACY方法、迁移/部署/契约/测试。其余audit计价仅为已批准契约最小适配，不重构规则引擎。

每批报告已测source/构建、金额分母、重复/冲突结果和DB实际净额，不能只返回接口200就通过。D后四服务都须真实使用，残余facade只可路由/组合，不能继续偷偷维护第二份账本。通过后停止，不自动执行06。
