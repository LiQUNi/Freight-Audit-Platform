# S02 A～C 分段交接（正式；按用户要求止于C）

## 1 授权、状态与版本

用户最新要求完成C即停止，D交其他Agent。本交接只覆盖A～C，不代表S02整体完成；不得自动启动D或Redis。

| 批次 | 实际提交 | 验收与证据 |
|---|---|---|
| A | 07b99cd2303d4cded6f8aa05332cd851f8f61477 | 121项0F/0E/8S，9组浏览器；reports/tech-upgrade/S02-A/20261217-100610 |
| B | 551a8dca335d5c6d0f2b82a5f94f86f7a32345b9 | 137项0F/0E/8S，10组浏览器，三轮DB基线；reports/tech-upgrade/S02-B/20261217-140926 |
| C | 037282882fb865ea1ac27783900a9f4ff4675273 | reports/tech-upgrade/S02-C/20261218-025940；最新主源码清单BFC6F961A0F8BAFDEA1175DC08B10FC8D48310DEA762DA719FA976132179D19A；完整verify148项0F/0E/8S + 同源/JAR最新Rabbit整类11项0F/0E/0S（去重149非单次149），14组浏览器最终各退出0；JAR59D51C39C27F9DF5BA5F1F46E343FCC30CDFD239651795AD58B418CAA1B2E591 |
| D | NOT_STARTED | 未实现worker-only、未完成两Rabbit worker与整阶段负载/回退验收 |

分支main；用户原AGENTS.md修改、旧v2_plan/删除和新docs/v2_plan/的计划迁移仍保留，禁止代为提交、stash/reset/clean。C代码HEAD 037282882fb865ea1ac27783900a9f4ff4675273，之后仅本正式交接、台账SHA补录与入口纯文档提交；该文档提交自身HEAD由git log和最终回复核对，避免自引用SHA。源代码已全部提交，最终只保留用户原有AGENTS/计划迁移修改。仅本地提交，未push/merge/tag/更新用户8086/8087。

## 2 实现入口与业务边界

- A：ParcelRelationRepository.startRun/claim/commitChunk/completeRun/failRun/cancelConfirmed/recoverRuns，ParcelRelationImportService.prepareRun/executeRun/resume，V35～37。执行者owner、有效租约、fencing token保护每块和发布；500票检查点与结果同事务；完整摘要校验后切换已发布指针。实际请求身份及动作权限在领取、每块及最终发布重验；输入manifest覆盖完整跨输入收费、调整、重复和合同依赖。QUEUED/RUNNING相关源写整体409中文拒绝，用户已明确批准保守互斥。JIT局部设置、UTC规范序列化均有真实反证，不改计价公式。
- B：HTTP ParcelRelations/BillCandidates→原源事实事务→prepare/freeze→ReconciliationDispatchRepository.request。输入、任务、dispatch和实际actor/generation同事务，调整/重复影响多输入时整体原子；真正提交后202，新批未发布仍能查看旧已发布结果及原合法案件。DB轮询有数据库全局2/租户1额度、有界线程与有限重试；普通页面有限轮询/进度/失败/继续/取消、刷新重进可查询，保留CSRF和服务器权限。V38～42。
- C：dispatch INSERT→V44触发器写Outbox；ReconciliationOutboxRepository.claim→事务外Rabbit发送/confirm→CAS SENT；ReconciliationRabbitTransport.receive→严格schema/精确DB目录→指定dispatch领取→复用原executeRun→持久finish→ACK。V43～45；最后正式迁移应用后不得改写。db/rabbit单选，rabbit模式不会自动DB执行；broker停机不回滚已提交源事实。
- 身份四层不能混淆：run.id是业务批次；dispatch.generation是人工新调度命令代次；fencing_token是每次执行领取代次；event_id是同dispatch/event_type下稳定消息ID。发布重试保持event_id，人工继续可新dispatch/generation/event，旧执行者不能写新代结果。
- 消息固定eventId/dispatchId/runId/generation/schemaVersion，≤4KB，无tenant/actor/合同/费率/原件/密码。租户与身份从DB取得；FORCE RLS、复合FK、运行角色非owner/non-superuser/NOBYPASSRLS。队列至少一次投递由DB幂等收敛，不宣称exactly-once/HA。
- Outbox确认ACK且无return才SENT，5秒confirm与3秒握手/RPC/checkout有界设置；失败1～60秒退避/10次上限，SENDING lease15秒。容量等待持久延后5秒；执行最多3次。真实ready count只区分BACKLOG/EMPTY/UNKNOWN，不能证明某条消息存在；仅EMPTY允许SENT未观察消费15分钟后的最多3次恢复，否则持久延迟/耗尽诊断。参数不是已实测生产RTO。
- 已完成/取消/历史终态重复no-op；DEAD Outbox+READY不能自动启动，授权resume生成新代；已完成业务不因晚到发布耗尽产生失败告警。DLQ原样回放被禁止，人工恢复仍经身份/输入校验及审计。畸形消息保留脱敏原因，不输出原payload。

## 3 实际验收、失败与限制

每批正式报告、commands.txt、XML/浏览器/DB/故障/性能及artifacts.sha256以唯一台账索引为准。跳过不算PASS；C最终完整148项/0F/0E/8S，新增方法后完整Rabbit类11项/0F/0E/0S，生产源/JAR相同且新增方法外原测试字节一致；补充11中的10项与完整回归重复，合并149唯一项不是单次149命令。14组浏览器最终各退出0，先前失败保留；build/coverage/browser索引均在C正式目录。

C保留首次失败及根因：旧S01“类路径无AMQP”断言只适用S01，保留Mapper只读/缓存/单路径/无Redis而限定读模型独立性；真实broker pause暴露发送前RPC无界，修复超时且不延长原12秒反例；已完成任务晚到Outbox耗尽的假告警；合法终态消息被DEAD目录过滤误入DLQ；共享故障场景仅等业务完成而未排空Outbox与broker unacked，补真实终态等待，不删队列、不改正确预期。最新MQ-19另外新增生产publisher实际缺失绑定的return用例；与较早完整verify分别记分母。

B DB基线：1200票/1200收费，预热1轮、3轮×5次手工复算、15次全成功/0错0超时。每轮P95提交1778.782/1520.831/494.076ms，端到端5758.369/4622.043/2582.351ms；nearest-rank，每轮n=5，端到端含观察延迟。raw reports/tech-upgrade/S02-B/1797559627402/performance；原build39629F0...。不能当作生产容量、Rabbit收益或十万票成绩。

原R4单负载十万票113.8秒/≤60秒目标未达继续保留；冻结留出、原三项OCR失败、未授权LIVE、IDEA GUI未点等历史边界不改写。当前没有真实客户退款、模型准确率或生产HA收益证据。无Redis，未用用户正式数据库造数或注入故障。

已可如实复述的工程成果：持久异步复算与HTTP解耦；数据库执行权/500票原子检查点/输入闭包/租户RLS；事务Outbox、publisher confirms/returns、manual ACK、有限恢复与幂等；真实PG/Rabbit及普通账号流程验证。性能比较与多实例最终成果留给D，不编造简历数字。

## 4 保留环境、启动与回退

- 隔离预览8096、PG127.0.0.1:55441/audit_r4_preview、audit-r4-preview-pg，标签r4-isolated；真实PID/JAR/hash/mode以work/r4/preview/state.json复核。PG持久volume保留，不清库、不docker compose down -v。
- Broker freight-audit-s02-mq-rabbitmq-1、标签s02-isolated、127.0.0.1:56796；独立volume freight-audit-s02-mq_s02-rabbit-data；RabbitMQ4.4.2-alpine@sha256:43337eefeadfb4e41a3ca19fc469f0bc93db4c318438767eea89c427c1bea657，无管理端口映射。Spring AMQP4.1.3/client5.37.1由既有Boot4.1.3管理。
- durable direct freight.reconciliation.v1，key run.requested.v1；quorum freight.reconciliation.run.v1；DLX freight.reconciliation.dlx.v1，DLQ freight.reconciliation.dlq.v1（7天/10000条）。prefetch1，两个consumer，consumer timeout1小时，单broker不代表HA；实际大任务/消费超时/持久卷重启待D。
- 凭据仅本机ignored work/tech-upgrade/S02-C/broker-credentials.json、work/r4/preview/runtime-password.txt和users.json；不得打印、提交、复制到报告。Broker非guest已核验；默认引导账号权限须在D部署收口继续核验，不声称生产最小权限部署已交付。
- compose.s02-mq.yml只负责独立broker；scripts/Start-R4Preview.ps1 -Reuse -ReconciliationMode rabbit需要环境RABBITMQ_USER/PASSWORD（本机安全读取work凭据），脚本验证资源/PID/端口，bootstrap明确db模式迁移。旧用户8086/8087不操作。不能对在途实例直接执行启动脚本覆盖；先验证归属、停止本Agent预览并核对所有持久意图。
- 配置audit.reconciliation.mode=db/rabbit；dispatch-enabled=false只关DB执行poll/consumer，publisher仍可运行。当前是单完整web进程承载consumer，尚无worker-only profile。不能直接再启动第二份完整应用：会启动原文档任务/恢复。D必须先做最小角色隔离并验证。
- DB模式是B已经验证的可运行方案；C完整回归中的DB模式无broker可运行已验证；跨模式切换/回退演练仍未执行。实际生产回退及跨模式在途排空/对账尚待D，不能只改环境变量就宣称已演练成功；迁移只前向，不回删表/旧数据。

## 5 接手入口和禁止事项

后继Agent先读AGENTS.md、HANDOFF.md、START-HERE、08-ledger、本交接、04-mq §6、07、09及A/B/C报告，再读实际源码/迁移/脚本；核对main/HEAD、用户改动、构建哈希、PID/端口/role/volume/模式和未完成任务。不可重做已通过A/B/C、改写V1～45或用旧R4台账维护升级实时状态。

下一条只读命令（PowerShell）：

```powershell
git status --short
git rev-parse HEAD
Get-Content docs/v2_plan/docs/tech-upgrade/08-ledger.md
Get-Content docs/v2_plan/docs/tech-upgrade/04-mq.md
Get-Content docs/v2_plan/docs/tech-upgrade/09-test-matrix.md
```

取得用户交给接手Agent的D指令后，建立S02-D工作卡（仅一个IN_PROGRESS），以C真实提交为base，先实现/验证worker-only角色，不并行启动原文档任务。D必须完成：两真实Rabbit worker及受控failpoint/独立进程kill（提交后发布前、confirm后SENT前、块中/1000检查点、完成后ACK前）、broker持久卷重启/消费超时/网络/DB暂停恢复、活跃租约不抢/旧token/取消发布竞争/撤权/共享事实/恶意消息与DLQ授权恢复；两租户负载和普通查询资源，原同步/DB/Rabbit三轮同数据性能与十万票原规模；明确模式回退演练、可复现部署/IDEA说明和全MQ/BASE/普通账号阶段收口。MQ-20/21/23/24/26/27/28/29等独立进程/完整部署负载断言不能由C的低层确认/租约模拟或B的DB模式证据代替。

性能证据分别报告submit/排队/执行/end-to-end，保留原错误/跳过/慢样本、CPU/查询量/锁等待等口径；发现不达如实定位，不用202冒充复算加速。若D修复需改已验收主源码，按工作卡白名单追踪失败断言、最小修复及完整回归，不破坏A～C不变量。禁止S03、远端push/merge、擅改资金/权限规则及用户保留改动。

## 6 最终交接核对

- C验收/本地提交完成，V45已冻结；主队列/DLQ ready/unacked0、93个dispatch DONE/93个Outbox SENT、在途复算/文档0。上述是验收时快照：PID16340、8096、model=false、rabbit模式。收尾复核时Docker API已不可连接，PID已消失、8096无监听；原因未确认。未删除容器/数据卷，当前资源状态须恢复Docker后核验，不能声称服务仍运行。
- 最终完整源码及C生产JAR不因本次纯文档收尾变化；按07规则不重复离线同源测试。原测试首次失败、脚本时序修复、文档解析单槽误并行失败均归档，不冒充首次全绿。
- 用户保留修改清单见08-ledger及最终git状态；无本Agent遗留业务源码或D占位实现，D工作卡未开工。

工作区迁移注意：用户尚未提交START-HERE、00～09规格、模板从旧v2_plan到docs/v2_plan的目录迁移，本Agent仅提交自己的台账/交接文件，未代交用户迁移。后继Agent应在同一本机工作区接续并保护该差异；单纯checkout当前Git提交不能假定新路径下所有计划文件已入Git，需先核验实际文件与用户迁移意图，不能自行补提交/重建规划。正式报告与work凭据、reports大证据为本机ignored资源，跨机器接手必须确认它们已按允许方式交接，不能把缺失证据算通过。

## 7 收尾后环境停止的明确接续

验收通过并本地提交后，最后复核发现Docker Desktop Linux engine命名管道不存在、8096连接拒绝、记录PID16340已消失。没有证据确认退出原因，不归因为权限、应用缺陷或用户操作；没有删除容器/volume。最新状态见C报告db/handoff-environment-stopped.json，历史V45/93 DONE/93 SENT/队列0为验收时实测，不能充当当前在线状态。

后继Agent先恢复本机Docker，再只读核对原容器label、保存端口与volume，不能重建库或down -v。此前实测Docker Desktop入口为C:\Users\l\AppData\Local\Programs\DockerDesktop\Docker Desktop.exe；文件存在时可用Start-Process配-WindowStyle Hidden启动。docker version成功后，只格式化inspect输出Name、audit.scope、HostConfig.PortBindings、Mounts，禁止直接输出含密码的完整Config.Env。核对audit-r4-preview-pg/r4-isolated/55441及原volume、freight-audit-s02-mq-rabbitmq-1/s02-isolated/56796及freight-audit-s02-mq_s02-rabbit-data；确认归属后再启动原容器。

确需启动C预览时，先确认8096空闲、构建JAR与59D51C...B2E591及当前主源一致，再从ignored broker-credentials.json安全载入环境变量，运行Start-R4Preview.ps1 -Reuse -ReconciliationMode rabbit，不打印凭据。以上只是环境恢复入口，不代表D已授权或回退演练已完成。本Agent按用户要求停止，D仍NOT_STARTED，新Agent依其用户指令接续。
