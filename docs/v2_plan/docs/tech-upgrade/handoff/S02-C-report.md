# S02-C 验收报告（PASSED）

- 授权边界：用户最新要求完成C后停止，整理A～C交接；D不启动。S02整体尚未完成。
- Base/main：551a8dca335d5c6d0f2b82a5f94f86f7a32345b9；C实现commit 037282882fb865ea1ac27783900a9f4ff4675273；暂存tree与commit tree、已验收生产源一致。禁止push/merge。
- 生产源清单SHA256：BFC6F961A0F8BAFDEA1175DC08B10FC8D48310DEA762DA719FA976132179D19A。JAR SHA256：59D51C39C27F9DF5BA5F1F46E343FCC30CDFD239651795AD58B418CAA1B2E591。V43～45已通过新库与隔离原V42前向升级，现已冻结，不得改写。
- 正式证据：reports/tech-upgrade/S02-C/20261218-025940/；逐文件摘要tested-source.txt、tested-tests-scripts*.txt、build-record.json、commands.txt、test-results、browser、db、faults/history、artifacts.sha256。报告大文件ignored，仅本机保存，不以缺失链接冒充证据。

## 业务结果与实现

原源事实/dispatch事务由V44触发器原子写Outbox；固定五字段/4KB消息，严格UUID/版本/数字/重复字段/尾随JSON校验。publisher短claim提交后才等待confirm，ACK且无mandatory return才CAS SENT；握手/RPC/checkout 3秒、confirm 5秒，有限指数退避与DEAD/审计/告警。消费者从DB精确映射取得租户/真实请求身份，沿A执行权/输入闭包/500票事务及B数据库全局2/租户1额度执行，持久finish后ACK。容量等待先写下一次唤醒，不tight requeue；终态/旧代no-op，DEAD待执行不自动恢复，人工resume重新授权并生成新代。

SENT对账真实观察队列BACKLOG/EMPTY/UNKNOWN：有积压或状态未知不按年龄重发，保留延迟诊断；观察空队列才允许15分钟后最多3次同event修复。不能据ready count证明某条消息存在。db/rabbit显式单选，rabbit不静默切DB；现阶段单完整web进程承载consumer，没有worker-only或HA，不宣称exactly-once。

变更仅AMQP依赖、消息/Outbox仓储与传输、指定claim及新迁移/授权、调度模式、隔离启动与验收脚本。MyBatis案件/合同读模型未引入MQ耦合，JDBC写事务/金额/规则/审核/CSRF/RLS/旧结果发布与案件不变量保留，无Redis。技术依据与边界见S02-C-transport-decision.md。

## 实际测试（分母分别保留）

1. `.\mvnw.cmd -B verify '-Daudit.testcontainers=true'`：退出0，148项0失败0错误8跳过，8:01；test-results/full、test-results/verify.log。原8项容量/规则性能/留出/LIVE/MyBatis性能门控跳过逐项记录，不计PASS。
2. 此后仅新增一个生产publisher缺失绑定测试方法，主源码/JAR不变；原测试文本去除新增方法后逐字节SHA一致，证据supplement-source-delta.json。最新整类ReconciliationRabbitHttpTest实际退出0，11项0失败0错误0跳过，1:11；test-results/supplement。两次覆盖去重149项（141通过/8原跳过），不是一次149项命令。无正确预期删除或新增跳过。
3. 同JAR、Rabbit模式、普通账号14组浏览器最终各退出0：原11组合同、文档DOCX、关系、调整/重复、案件核销、XLSX附件、图片、账单表、跨企业安全、18页面显示、告警；另输入互斥、异步交互、真实重启1200票续算/取消。browser/summary.json逐项记录命令、时刻、原始输出；各*-final有截图/API/DB证据。浏览器等待脚本后续最小加强，只影响测试，主源/JAR不变；金额/角色/20秒导航期限保留。

| 断言 | 实际入口及结果 | 证据 |
|---|---|---|
| MQ-18 | actual HTTP 202，真实broker停机仍提交PENDING，无DB执行，恢复后完成 | RabbitHttpTest.brokerUnavailablePreservesCommittedIntentThenRecoversWithoutDbExecution |
| MQ-19 | 真实mandatory return、生产publisher缺失绑定、reject-publish NACK、Docker pause确认超时；未误SENT/无长DB事务 | Rabbit全类11项、supplement日志 |
| 原子性/安全 | Outbox INSERT人为失败后原件/源行/run/dispatch/outbox实际0；FORCE RLS/无上下文不可读/FK；固定消息字段拒绝伪造，脱敏DLQ | SchemaTest、RabbitHttpTest、MessageTest |
| 重复/终态 | 同event领取lease到期重发、完成后重复不改行数/摘要/token；晚到传输DEAD不误报业务失败；终态精确匹配ACK | RabbitHttpTest相应用例；独立进程kill完整断言留D |
| MQ-25本批 | DEAD不自动启动待执行，越权resume拒绝，合法resume新generation完成并解决告警；不提供任意DLQ payload回放 | publisherExhaustion...及终态重复反证 |
| 积压/丢失 | 实际保留队列消息时不重发；移除本测试事件模拟丢失后同event恢复，一次业务完成 | backlogIsNotReplayedButMissingDelivery... |
| 普通账号/兼容 | 14组真实界面/API；补收2/重复3个run均真实等待，原10.00/20.00/核销金额/角色不变 | browser/summary.json、各最终证据 |

MQ-20/21独立进程kill、MQ-23两Rabbit worker、MQ-24块中/1000点故障、MQ-26持久volume重启/消费超时、MQ-27部署角色/模式回退、MQ-28混合负载/原规模性能、MQ-29整阶段收口尚待D；本报告不将这些整体标PASS。A/B的有效证据继续保留，不冒充Rabbit两进程验证。

## 环境及真实恢复

Windows、JDK21.0.11、Docker29.8.2、PG16.16，详细CPU/RAM/Node/Playwright与版本见db/environment.json。Boot4.1.3管理AMQP4.1.3/client5.37.1，dependency tree实际归档。真实Rabbit4.4.2-alpine固定digest43337eef...bea657，quorum主队列/持久消息/手动ACK/prefetch1/两consumer、DLQ classic 7天10000条；单broker不是HA，1小时consumer timeout只是配置，完整故障证明留D。

隔离8096/55441 audit_r4_preview、audit-r4-preview-pg；Rabbit loopback56796独立s02-isolated volume，无管理端口。最终runtime角色非owner/non-superuser/NOBYPASSRLS、Outbox FORCE RLS；93个dispatch DONE、93个Outbox SENT，复算/文档在途均0，主队列/DLQ ready及unacked均0。最终PID/模式/哈希见db/preview-state-final.json；保持rabbit模式，原用户8086/8087及其数据库未造数、未发布、未故障注入。凭据仅ignored work，报告/命令不含真实密码或模型输入。

## 首次失败及修复（不删除历史）

- 旧S01全类路径无AMQP断言与新S02授权冲突：只限制案件/合同读模型不耦合AMQP，保留Mapper只读/cacheless/单路径及无Redis断言，不删除用例。
- 真实pause首次阻塞34.89秒，原12秒deadline不变，补齐发送前握手/channel RPC超时后通过。
- 晚到Outbox耗尽对已完成业务假告警；终态合法重复被过滤误DLQ：各有真实失败断言和最小SQL修复，DEAD+READY仍拒绝。
- 测试仅等业务DONE未排空Outbox重试/unacked导致串场：用真实publisher和PG+broker终态等待，不清队列、不改预期。停自动publisher的测试以真实poll推进原backoff，不伪造立即恢复。
- 调整浏览器只等当前input/过早捕获URL runs，导航超时；保存首失败和DB时序，原HTTP未保存不伪称抓到409。最终从真实202响应取得补收2/重复3个run并逐项GET至COMPLETED，保留原金额和导航期限；原失败见browser/history。
- 合同/XLSX验收误并行触发既有DocumentParser单槽保护：保留失败任务诊断与日志，文档类串行验证通过，没有改动文档解析规则或扩大MQ范围。

## 性能、限制及退出

C没有完成Rabbit vs DB/原同步的三轮性能对照、十万票原规模、多实例资源/生产容量或回退演练，全部NOT_RUN并交D；不以202替代计算耗时。B的1200票三轮×5基线与原R4十万票113.8秒/≤60秒未达分别保留，不能互相替代。LIVE未授权/原留出和原OCR失败分母不改写。Broker非guest不等于生产最小权限部署，账号/worker-only等D继续核验。

本批功能与对应真实验收通过；报告/差异/秘密/显式35文件Git门禁通过，C已本地提交037282882fb865ea1ac27783900a9f4ff4675273。按用户要求仅完成A～C正式交接及纯文档补录后停止，D NOT_STARTED，S02整体未完成。

## 收尾时环境状态补录
2026-12-18T07:16:16.1783183Z：验收之后只读复核发现Docker API不可连接（dockerDesktopLinuxEngine命名管道不存在），PID16340不存在、8096无监听。当前STOPPED/UNAVAILABLE，退出原因未确认，不能把验收时snapshot理解为此刻仍运行。此前完整回归/11项补充/14组浏览器是真实已执行证据，本次环境复核失败不计PASS。未删除容器或volume；最后核验信息保留，当前资源状态待Docker恢复后重查。详情db/handoff-environment-stopped.json，恢复入口见正式A～C交接。
