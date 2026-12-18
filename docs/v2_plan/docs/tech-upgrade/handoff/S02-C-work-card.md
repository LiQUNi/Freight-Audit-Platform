# S02-C 工作卡（PASSED）

- 授权：完整 S02、批准源事实保守互斥；2026-12-18 接续。只按 A→B→C→D。
- Base/main：551a8dc（实际完整 SHA 见台账补录）；A/B 已验收并本地提交。AGENTS.md 与用户计划迁移继续保护，不暂存。
- 上批证据：S02-B/20261217-140926，137项0F/0E/8S、10组浏览器、三轮DB基线。B最终JAR SHA39629F0A86F485AD0BFE5F7358DC64EFAE8A29C6EB1ADDCD9E14C55C36DE9A56。
- 入口：HTTP→原源事实事务→ReconciliationDispatchRepository.request→新增Outbox；publisher短claim→事务外confirm→CAS SENT；consumer严格消息→数据库映射/原执行额度→原executeRun→持久finish→ACK。
- 当前事实：V42持久dispatch、DB轮询2槽/租户1槽；没有Rabbit依赖或服务。目标是可靠跨进程分发，保持原金额、权限、500票原子检查点及发布指针。
- 允许：pom.xml增加Boot管理的AMQP依赖；新增reconciliation消息/Outbox仓储与ingestion分发组件；现有dispatch.request/worker最小接入与模式选择；RuntimeDatabaseProvisioner新函数权限；V43起新迁移；application配置；独立隔离MQ Compose及测试脚本；真实PG/Rabbit测试。既有HTTP/UI合同不再扩大。
- 排除：V1～V42改写、Redis、文档任务迁MQ、计价/状态机/全站重构、用户8086/8087及其数据库、生产volume操作。INV-01～14全部适用。
- 技术合同：db/rabbit单选；outbox与dispatch同事务；固定五字段/4KB消息，不信任消息身份；correlated confirms+mandatory returns；有限退避，确认前不SENT、业务持久化后ACK；broker故障不静默切DB。消息至少一次，数据库执行幂等，不宣称exactly-once或HA。
- 安全：真实租户从受限DB目录解析；RLS/FK与非owner运行角色；凭据仅环境或ignored work；日志不记录消息正文。DLQ只允许运维隔离，不提供任意回放入口。
- 官方核查：Spring Boot4.1 AMQP文档、Spring AMQP4.1 confirms/returns、RabbitMQ confirms/consumers；实际dependency tree和broker镜像版本在报告锁定。
- 环境：隔离Testcontainers PG16/RabbitMQ，测试使用独立端口/volume；既有8096/55441仅在构建确认后用于普通账号验收。无LIVE模型调用。
- 验收：MQ-18～22/25及C涉及23/26/27；先真实原子事务/确认返回/映射非法消息反例，再broker不可用/恢复/重复消费；完整离线、普通账号回归、证据与Git门禁。D仍单独完成全部两worker故障/负载矩阵。
- 退出：强制断言通过、报告及真实本地commit后才进入D。预期commit：feat(mq): publish durable reconciliation dispatch through outbox。当前尚未声称C完成。
- 浏览器部署接入：scripts/Start-R4Preview.ps1仅增加显式db/rabbit参数、核对独立S02 broker归属和读取环境凭据，默认仍db；scripts/accept-r4-run-recovery.mjs重启时保留已核验模式；isolated/r4-isolated、两个S02验收脚本仅增加S02-C任务编号，原端口/角色/JAR保护不放宽。必要性：C真实普通账号和原1200票恢复流程必须走已测Rabbit构建，不能重启后误回DB模式冒充MQ验收。
- 历史测试fixture接入：ReconciliationDispatch{Request,Process,Schema}Test原手工最小授权需增加新Outbox表的RLS受限DML，触发器与同事务回滚仍必须真实运行；Schema追加Outbox事务与无上下文反证。未改正确业务预期。
- 全量反例发现的阶段冲突：MixedPersistencePerformanceTest.mixedLayerStaysReadOnlyCachelessAndSinglePath第99行要求整个类路径缺少AMQP，实际因本次明确授权的S02-C依赖而FAIL；MB-22的“无MQ”是S01退出断言，用户AGENTS §3/§6及04-mq §5明确要求S02引入MQ。最小范围只将该断言调整为S01案件/合同Repository不含AMQP耦合；所有mapper只读、cacheless、单一查询路径及Redis缺失断言保留。不删除测试、不增加跳过，保留本次全量失败并重新完整验证。
- MQ-19真实失败：ReconciliationRabbitHttpTest.actualPausedBrokerTimesOutConfirmationWithoutHoldingDatabaseTransaction，Docker真实pause后Future.get(12s)超时、测试耗时34.89s；send()完成前连接/channel RPC未被confirm Future的5s覆盖。最小修复范围ReconciliationRabbitConfiguration的底层client handshake/RPC/shutdown及channel checkout超时；不延长正确测试等待，必须原反例和最终完整回归复验。
- 补充真实边界反例：timeout-and-late-confirm.log中原暂停场景已通过（12秒上限不变），10项Rabbit测试仅latePublishExhaustionDoesNotRaiseUnresolvedFailureForAlreadyCompletedBusiness失败：已完成业务仍生成1条未解决的RUN_OUTBOX_DEAD（预期0）。Outbox维护仅查看传输耗尽未区分已完成/取消业务；V45在告警插入处排除终态，仍保留传输DEAD及审计，不伪标SENT或更改结果。此前V43～45仅用于一次性测试库，尚未应用用户/持久预览库或提交；最终新库/前向升级重新验证。
- 04-mq §5.2对账闭包补足：先前只按SENT年龄重发，没有实际区分队列积压与丢失，不满足规格。限定OutboxRepository/Transport.reconcileDeliveries与V45，使用真实RabbitAdmin队列ready count作为BACKLOG/EMPTY/UNKNOWN证据；积压或未知只记录延迟告警，不重发；只有观察EMPTY才允许有界同事件修复（3次，仍无消费则DEAD）。不声称queue count能证明某条消息存在。MQ-19正常publish短claim不先等待该网络查询，独立30秒维护做状态观察。测试先真实保留积压验证0次重发，再移除该测试事件模拟丢失、验证同event修复及一次业务完成。此变更发生在023846源码清单之后，正在运行的verify-final.log只能证明093766...前一源码，不能作为最新提交门禁；必须对新源码重新完整验证。
- verify-frozen.log真实全量发现测试生命周期不完整：NACK场景新事件attempts预期1实际0（前一完成业务仍有可重试Outbox，publisher先处理旧事件并按故障策略返回）；随后空队列修复收到上一场景event而非本场景。原waitQueueEmpty仅查dispatch CLAIMED/ready count且固定200ms，未覆盖PENDING/SENDING与unacked。最小修复仅测试fixture：场景前调用真实publisher推进有限重试，查PG Outbox/dispatch及rabbitmqctl ready/unacked三者终态，不清队列/删消息、不降低金额/消息身份/NACK预期。原失败保留，最新补充已完成+Outbox DEAD合法重复ACK反例后再复验。
- completed-duplicate-red-compiled.log真实反例：合法COMPLETED重复在Outbox后续DEAD时进入DLQ（预期数量不变0，实际1），与04-mq §5.3终态ACK冲突。V44目录之前将全部Outbox DEAD都拒绝，最小修复仅允许dispatch DONE/DEAD的精确匹配历史事件继续映射并no-op；DEAD Outbox + READY仍拒绝，新增反证确保不能自动启动待执行任务。另pause恢复用例原关闭自动publisher一小时却只手工poll一次，遇到真实暂时失败后无下一poll，30秒等待失败；测试await中驱动真实publisher（不改数据库backoff/30秒deadline/预期状态），不伪造立即恢复。首次编译long队列计数误用int失败记录另存completed-duplicate-red.log，改为long后才执行断言。
- MQ-19覆盖增强：原mandatory return测试真实验证broker ACK+return与Outbox CAS，但直接调用仓储，尚未通过production publish()完整入口。保留原用例，新增第11项：临时删除隔离主队列绑定→实际transport.publish→断言PENDING/未执行→恢复绑定→真实有限重试完成。只有测试变化、生产源BFC6...不变；本次完整verify后补跑整个最新Rabbit测试类，分别保存命令/分母，不把新增测试伪称已在旧完整verify执行。若生产源/JAR发生变化则重新完整验证；未变化时依07 §1同源证据复用规则组合完整回归与新增全类覆盖。
- 浏览器首次调整流程失败：r4-adjustments-workflow line44导航20秒超时，actor d03_b8f156a6；实际ADJUST_CONFIRM在03:12:11.985562Z创建两个run，当前Nov输入03:12:13.221266Z完成，另Oct到03:12:18.324106Z完成。原waitForPublishedInput只检查当前input即继续导入共享原票的December，未等UI URL runs参数中的全部受影响任务；原HTTP响应未保存，不伪称已抓取409。实际sourceguard调用链与独立UI409验收均存在。白名单增加scripts/reconciliation-wait.mjs：保留原300秒真实终态等待上限及20秒导航断言，追加从URL读取的全部run真实GET状态校验，任何失败/取消/中断仍失败，不重发业务POST，不改金额预期。只需重验受影响浏览器及记录脚本新hash，生产主源/JAR未变，不重复离线同源基线。
追加URL runs等待后同一导航仍失败，不能只凭时序推测判定根因；增加accept-r4-adjustments-workflow.mjs最小诊断：仅保存关系POST状态/run IDs/detail、失败页面与截图，不记录密码/Session/请求原件。原金额、角色、导航20秒、终态预期保留；抓实际失败响应后再决定最小修复。
调整诊断版一次通过仍不能用偶然通过解释前一次失败；进一步查UI时序：helper在提交response应用到URL runs之前可能捕获空/旧runs。最终验收脚本在click之前注册真实POST response，要求202及补收2/重复3个run，向helper显式传该响应中的run IDs并逐项GET至COMPLETED；保留旧金额和20秒导航，不凭URL时序猜测。合同与XLSX并行另触发原DocumentParser单槽tryAcquire保护，文档任务8d39fc29...诊断失败；这是原受限解析契约，C不改文档规则，后续文档类浏览器串行、原失败归档。

验收收口：主源码BFC6.../Jar59D51C...；完整148 0F/0E/8S + 最新Rabbit整类11 0F/0E/0S，同生产源/JAR，14组浏览器最终退出0，角色/迁移/队列/在途核验通过，diff/秘密/35文件范围预检通过。READY_TO_COMMIT；真实SHA待提交后补录。本Agent止C，D未开始。

提交后补录：C真实实现037282882fb865ea1ac27783900a9f4ff4675273；主源与commit tree核验一致。按用户最新要求A～C正式收尾，本Agent止C，D不启动。此前IN_PROGRESS/READY及失败记录保留为历史。
