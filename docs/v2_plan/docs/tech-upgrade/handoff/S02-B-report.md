# S02-B 验收报告（原提交前记录）

提交后补录：B已PASSED，真实实现551a8dca335d5c6d0f2b82a5f94f86f7a32345b9。下面‘尚无commit’为原报告历史正文，不覆盖本补录和唯一台账；原验收证据/hash不改写。

- 授权：完整S02；保守源互斥策略已明确批准。顺序A→B→C→D；未授权S03/S04。
- 分支/main，base与上一批实现commit `07b99cd2303d4cded6f8aa05332cd851f8f61477`。B尚无完成commit，禁止push。
- 最终主源码指纹 `6BBB21A17CBAF748C326F4619EABB525E2C012CB1FF265078E91772ED6DBF844`（tested-source.txt，pom及全部src/main文件）；verify-final-cause.log退出0，137项0失败0错误8项原门控跳过，9:50。最终JAR SHA256 `39629F0A86F485AD0BFE5F7358DC64EFAE8A29C6EB1ADDCD9E14C55C36DE9A56`，已部署并完成以下同构建验收。旧source/JAR/失败日志不混作最终通过。
- 隔离：真实PostgreSQL16 Testcontainers及受归属/PID/JAR/角色检查保护的8096/55441 audit_r4_preview；运行角色非owner/non-superuser/NOBYPASSRLS。没有在用户8086/8087造数或注入故障。模型密钥为空，无RabbitMQ、Redis。

业务结果：源、run、dispatch同事务，确认/续算/调整/重复复核返回持久202；已发布相同文件仍200+duplicate。后台身份来自DB，按原动作重验。数据库原子全局2/租户1领取与租户1000待处理容量，短事务领取后执行500票事务；最多3次基础设施重试，失败/耗尽有诊断、审计和告警。新结果完整发布前保留旧发布指针与合法案件操作。

V38 dispatch的generation独立于fencing_token；V39元数据容量锁无运行角色直接DML；V40短事务调度mutex不参与源事实互斥；V41补过期耗尽审计/告警、取消优先和旧live lease占位；V42补建可验证旧队列调度意图，不兼容旧checkpoint明确要求重算且保留offset/token。V1～V37未改。Spring生产使用真实dispatch四参数构造器，独立核心执行回归保留原构造器；异步契约由完整Spring/真实runtime测试及普通账号浏览器证明。

页面新增中文提交/排队/进度、多个关联任务、有限单活动轮询、退避、终态/pagehide/401/403/404停止、网络中文诊断与手动读取重试；不自动重投业务。原CSRF/租户/角色/金额/审核状态机不变。

| 验收 | 实际测试/断言 | 最终状态 |
|---|---|---|
| MQ-09 | AsyncHttp.importDispatchFailure：原件/源/输入/run/dispatch全事务回滚；Schema事务回滚/RLS/FK | PASS |
| MQ-10 | AsyncHttp.secondAffectedIntentFailure：第2个意图SQL故障，调整与全部runs/意图/旧指针原样回滚；恢复后2任务成功 | PASS |
| MQ-11 | AsyncHttp普通OWNER真实runtime 202、重复200、CSRF；真并发同文件同run同意图；旧FAILED resume碰新active清楚409 | PASS |
| MQ-12 | DispatchProcessTest独立JVM被kill后替代JVM找到已提交READY并发布，无第二文档/web实例 | PASS |
| MQ-13 | accept-s02-async-workflow：真实网络abort/中文/停止/重试仅读取/刷新/390/终态停止；9组原流程 | PASS |
| MQ-14 | queued cancel与DB领取门竞争、无新输入发布且终态不复活；原500票取消/最终发布/旧token回归 | PASS |
| MQ-15 | 4并发JDBC调度者共享2名额/租户1；有live lease不偷；1000容量拒绝全准备、无孤立run | PASS |
| MQ-16 | 真实40001在第501行故障，保存500、最多3次；实际1次重试完成1200无重复/告警解除；耗尽与过期审计告警 | PASS |
| MQ-17 | queued新输入eligible为空、无半批；旧发布可读/合法建案，重算发布后旧分配不丢失 | PASS |

必要依赖修复及根因：

1. resolveOriginal SQL已筛选ORIGINAL但漏line_kind投影，可选target被误拒；只补1列，保留原资格校验。
2. 相同文件真并发，dataset ON CONFLICT返回已有input后仍写warehouse造成唯一键失败；两处已有input统一锁与复用，不改hash或收费身份。
3. 旧失败resume碰新active原先由partial unique报错；增加稳定input锁内显式409，回滚全部新意图。
4. 网络错误直接显示浏览器Failed to fetch；真实abort反例后仅复算轮询catch改中文，保留停止和重试行为。
5. A执行器为保留外部异常语义包装DataAccess为IllegalState，导致新worker误判瞬时失败；真实40001反例（offset500、DEAD/attempts1）后仅沿cause链识别限定瞬时类型/SQLSTATE，不扩大任意异常重试。

过程日志均保存于resume/test-results。曾有测试fixture在bootstrap后创建序列而未给runtime该测试序列usage，已明确单独授权并断言之前无权限；不扩大生产权限。容量测试共享数据库中的另一租户1000行导致未限定space的计数断言失败，修为本场景space计数，未删场景/缩样本。旧完整136项0F/0E/8S两轮不代表cause修复后的最终137项，当前最终全验完成前不提交。

性能：benchmark-s02-db.mjs真实普通账号/API执行，固定1200票/1200收费行、1次预热、3轮×5次手工复算；15次成功、0错误、0超时，原始样本与环境/seed/资源边界数据见performance/db-baseline/benchmark.json。JVM/DB/池/并发见environment.json；源CSV及SHA一并保留；分位为nearest_rank，每轮n=5，样本小、不作为生产容量结论，不只挑最快一轮。

| 轮次 | 提交P95 ms | created→start P95 ms | claim→发布P95 ms | 客户端端到端P95 ms | 顺序完成run/s |
|---|---:|---:|---:|---:|---:|
| 1 | 1778.782 | 2527.897 | 1883.362 | 5758.369 | 0.198166 |
| 2 | 1520.831 | 2196.991 | 1490.909 | 4622.043 | 0.257328 |
| 3 | 494.076 | 1337.299 | 919.598 | 2582.351 | 0.373974 |

统计口径：PG created→start包含事务内准备，不是纯提交后的队列等待；执行为claim开始到完整发布，包含验证/检查点；客户端端到端包含1秒状态观察延迟。边界DB事务计数不是SQL查询总量；peak DB CPU、累计锁等待时长及生产容量未测，不虚构。三轮明显有预热变化，如实保留全部值。1200不替代D阶段十万票；历史R4十万票113.8秒、≤60秒未达保留，未用202时长掩盖计算耗时。

最终MQ-09～17全部PASS，以最终XML/同JAR证据为准。10组浏览器（async UI/关系/调整/互斥/案件/合同/安全/图片/账单表/真实重启恢复）全部退出0，命令/时间在browser/*-command.json；旧red命令退出1保留但不计PASS。正式证据已复制到browser/*-final；原始路径从对应log首行可追溯。

2026-12-18接续时Docker Engine及预览已停止，最后重启脚本在预检查失败、未进入业务。自主恢复Docker29.8.2，验证原r4-isolated容器/127.0.0.1:55441/原volume归属后-Reuse，同一39629F0 JAR恢复8096，未清库/重建volume；随后真实重启1200票/续算/取消通过，并独占执行上述基线。环境恢复记录见faults/environment*与recovery-environment-unavailable*。该环境事件没有伪装成通过；后续成功命令另行保留。

源码复核未变化，DB V42/非owner/non-superuser/NOBYPASSRLS、dispatch FORCE RLS和capacity无直接INSERT证据在db/runtime-final.json；普通模型不可用，LIVE/容量/原性能/holdout开关8跳过逐项在test-results/summary.json，不计PASS。当前只剩Git staged diff/敏感信息与本地commit登记；提交后才进入C，再D。无外部权限或未定产品决策阻塞，不进入S03。
