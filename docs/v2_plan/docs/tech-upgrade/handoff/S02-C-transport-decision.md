# S02-C 技术选择与验证边界

- 状态：实施中；不替代08-ledger或验收报告。授权来自完整S02及04-mq §5，不新增产品收费、状态机或Redis决策。
- 问题：B已让HTTP提交与计算分开，并持久化请求身份与调度意图；C需要在跨进程分发时覆盖业务提交/网络发布/数据库记账之间的断点。业务权威仍是PostgreSQL，消息不能携带可冒用的身份或源事实。
- 选择：在原源事务的dispatch INSERT触发器内写Outbox，短事务领取事件后才访问broker。correlated confirm ACK且无mandatory return才CAS SENT；超时或未知结果允许同event重发。消费者从精确五字段定位DB记录，保留B全局2/租户1额度和A执行token/500票事务，业务及dispatch提交后ACK。确定业务失败不无限重试，权限撤销沿原动作重验。
- 替代方案：B的DB模式保留为明确可用方案；单次afterCommit发送没有持久恢复链，不满足断点要求。Rabbit模式不自动启动DB执行扫描；切换必须停止旧调度源并对账，完整切换演练属于D。
- 版本证据：既有Boot4.1.3管理Spring AMQP4.1.3及Rabbit Java Client5.37.1，实际dependency-tree已归档；没有升级Boot/JDK或引入Redis。真实broker4.4.2-alpine固定manifest digest43337eef...bea657，独立Compose/volume/loopback56796、非guest账号，管理端口不暴露。
- 队列：durable direct exchange、quorum主队列、持久消息、manual ACK、每consumer prefetch1，两consumer；consumer timeout配置1小时。单broker不构成HA；不能宣称exactly-once。超时与持久卷重启的完整两worker证明留在D，不把配置本身算验收。
- 发布等待：首次真实pause暴露发送前channel RPC超出5秒confirm等待范围，已增加握手/RPC/checkout 3秒和shutdown 1秒；原12秒测试deadline保持，复验通过。不能据此声称任意生产网络故障均在12秒内恢复。
- 对账：真实broker队列ready count区分BACKLOG、EMPTY与UNKNOWN，不能证明某个event是否存在。有积压/状态未知时记录持久延迟告警，不按等待年龄重发；观察空队列才对SENT/READY超过15分钟事件执行最多3次同event修复，仍未消费则DEAD/审计/告警。容量等待通过5秒后持久唤醒推进，不计为broker发布失败。这里的时间/次数是配置策略，不是已实测生产RTO。
- 安全：固定4KB/五字段allowlist、UUID/正整数/版本/重复字段/尾随JSON校验；tenant/actor从DB确定。畸形消息不保留原正文或原headers，先确认脱敏DLQ记录再ACK；不得任意回放payload，恢复走有权限的resume并形成新generation。DLQ最多10000条/7天；实际broker账号、volume和权限在部署报告核验，不把“非guest”写成生产安全认证。
- 实际反证与修复：真实mandatory return、真实reject-publish NACK、broker停机、真实pause、Outbox插入全链回滚、重复投递、发布领取lease到期同event重发、DEAD授权恢复、积压不重发/移除测试事件后修复、已完成任务不误报告业务失败。最新10项Rabbit定向0F/0E/0S；完整回归与普通账号浏览器仍须对应最后冻结源和JAR，不以中间绿代替。
- 收益边界：当前证明的是可靠分发行为，不声称Rabbit比DB polling更快；三轮同口径性能、多实例故障与回退、普通查询资源隔离及原10万票对照须在D实测。原R4 113.8秒/≤60秒未达和未授权LIVE继续保留。

依据：[Spring Boot AMQP](https://docs.spring.io/spring-boot/4.1/reference/messaging/amqp.html)、[Spring AMQP confirms/returns](https://docs.spring.io/spring-amqp/reference/4.1/amqp/template.html)、[RabbitMQ可靠性](https://www.rabbitmq.com/docs/reliability)、[RabbitMQ消费者](https://www.rabbitmq.com/docs/consumers)。
