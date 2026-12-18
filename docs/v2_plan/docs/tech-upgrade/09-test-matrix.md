# 验收断言矩阵（规格；全部待执行）

通用规则：测试 ID 对应真实测试方法/脚本/手工步骤与证据；关键安全/资金/一致性断言全部为硬门禁。除明确条件分支外不可 N/A。每个失败保留首次失败证据、修复原因、复测，不修改预期迎合实现。执行顺序按当前批次；阶段收口重新确认全部适用项。B=基线，M=MyBatis，Q=MQ，R=Redis，F=最终。具体业务规格以 03/04/05 为准。

## BASE（S00，所有批次回归）
| ID | 场景与操作 | 必须断言 |
|---|---|---|
| BASE-01 | 真实 repo/环境核验 | HEAD、dirty、JDK/DB、角色、迁移、隔离标签、端口、JAR hash 实际记录 |
| BASE-02 | 全量离线 Maven | 无新增失败/错误，关键项不跳过，原跳过分母与原因保留 |
| BASE-03 | 原普通账号 UI 全链 | 原11组覆盖分母，真实 API/DB 状态与角色一致 |
| BASE-04 | A/B/个人/撤权/CSRF | 读写拒绝、无跨租户行或关联、错误不泄漏 |
| BASE-05 | 合同证据/费率与原单据 | 发布/撤回/版本、交运日期、原件 hash、金额单位精度不变 |
| BASE-06 | 账单补收冲销与重复 | 保留真实多行，资格、净额、异常和历史原件不变 |
| BASE-07 | 案件分配/核销并发 | 不超差额/认可金额，重复流水一条，冲销与结案不变 |
| BASE-08 | 1200票中断与恢复 | 500票事务、checkpoint、摘要、无半批发布 |
| BASE-09 | 冻结留出与历史失败 | 不改样本/分母、真实 LIVE 授权、未达60s独立保留 |
| BASE-10 | 安全日志/配置 | 无密钥、模型原文、身份令牌、跨租户数据泄露 |

## MyBatis（真实 PG16、runtime role、实际 Bean）
| ID | 操作 | 断言 |
|---|---|---|
| MB-00 | 启动与 dependency tree | 正式兼容版本、无冲突、无多业务 DS、应用无外部组件可运行 |
| MB-01 | 同 TenantTransactions 内 JDBC/Mapper probe | pg_backend_pid、audit.tenant/actor、current_user 相同；受包装 DS |
| MB-02 | JDBC insert→Mapper read→强制异常→新事务查 | 同事务可见、异常后数据库实际行不存在；成功提交反例可见 |
| MB-03 | Mapper read→JDBC update→Mapper read | 同事务不返回旧值；无跨会话二级缓存 |
| MB-04 | 池 size=1 A→B→无上下文→A，异常/回滚/多线程 | 无租户泄漏，真实连接复用证据，权限撤销后拒绝 |
| MB-05 | 直连 runtime SQL 跨租户 select/FK/错误 ID | RLS 与复合 FK 实际拦截，运行角色非 owner/bypass/super |
| MB-06 | Worker thread 有/无 context、嵌套事务 | 重新验证身份、线程清理；禁止隐式跨 tenant 切换或错误提交 |
| MB-07 | 新旧案件列表对照（LEGACY/RELATION） | 行/字段/金额/空值/旧时间排序组一致，allocation 不膨胀 |
| MB-08 | 详情三段查询 | 分配、最新修订、流水、reversed、顺序、时间、金额完全一致 |
| MB-09 | accepted=null/0/正数、负冲销、DISPUTE_SENT | remaining/pendingReceipt/tracking/statusLabel 精确原行为 |
| MB-10 | 未知 ID/跨 tenant/已撤权、各种角色 | HTTP 状态/body 等价，无越权数据，actions 不变 |
| MB-11 | 原建案→自审拒绝→批准→回执→核销/冲销 | 原 SQL 锁、并发和金额不变量，无新写 Mapper |
| MB-12 | status/source/tracking/q/date 单独组合 | 逐条预期 IDs、日期 UTC 边界、中文、字面通配符 |
| MB-13 | 非法 enum、limit0/201、负 offset、溢出、反向日期、注入 | 400 或按契约字面匹配，数据库未泄漏/写入 |
| MB-14 | 多同时间案件、页首/末/超界、并发更新时 count/list | 固定快照稳定排序，count 同谓词，静态数据无漏重 |
| MB-15 | 原 GET 数组和 eligible 运单分页 | 原响应形状/结果/分页对象不变 |
| MB-16 | 普通账号 UI 筛选/重置/翻页/深链接/提交刷新 | 实际结果正确，权限与 XSS 防护不变 |
| MB-17 | 合同版本列表旧新 SQL oracle | terms 字符串、previous/candidate null、证据快照匹配、原排序 |
| MB-18 | 合同 carrier/contract/status/effectiveOn/分页/组合 | 起止日均包含，非 PUBLISHED 仍可按日期筛，计价选择不受影响 |
| MB-19 | A/B 合同候选/版本关联、撤权与非法输入 | 所有 JOIN 含 space，真实 RLS，不泄露原件 |
| MB-20 | 普通账号修订/送审/退回/复核/发布/撤回/附件 | 页面筛选后操作目标正确，重叠日期保护与证据校验不变 |
| MB-21 | 旧新同形查询3轮、EXPLAIN/SQL count | 数据同口径，P95 目标、无 N+1/明显退化，真实报告 |
| MB-22 | 最终无二级缓存/无写迁移/无生产双读/无 MQ Redis | diff+dependency+完整回归，handoff 可复现 |

## MQ（A/B 无 broker；C/D 真 RabbitMQ、PG、独立进程）
| ID | 操作 | 断言 |
|---|---|---|
| MQ-01 | 同 input 两个并发 startRun | 至多一个 active，真实 PG 事务非 aborted，合法重复返回同 run |
| MQ-02 | 旧 FAILED resume 与新 active 竞争 | 不能激活两个不同摘要，明确拒绝 |
| MQ-03 | 旧 token/过期 owner 写 chunk/complete/fail/cancel | 影响0、事务回滚、旧发布/告警不被篡改 |
| MQ-04 | 两实例启动/扫描，活跃/过期/取消请求 lease | 活跃不抢，过期 CAS 恢复，审计完整 |
| MQ-05 | 权限撤销、role 变化、缺失 actor | worker 重验失败，不执行/发布，状态可诊断 |
| MQ-06 | 调整/重复/收费修订/合同发布与在途任务竞争 | 锁闭包反证；冲突无部分写入，独立任务可并行，摘要不混合 |
| MQ-07 | 每块/最终完整性、runTerms 并发 | 500票 checkpoint 同事务，缓存不串代，完成摘要正确 |
| MQ-08 | 旧 checkpoint/新实现、依赖变化 | 不沿用不兼容 checkpoint，不误发布 |
| MQ-09 | 导入事务人为失败（源/任务/dispatch 任一点） | 所有必要数据原子提交或全部回滚 |
| MQ-10 | 调整/重复影响多个 input，任务创建中途失败 | 财务事实及全部调度意图原子；无漏算 |
| MQ-11 | HTTP import/resume/recalc/调整/重复入口 | 202 表示持久提交，保留字段、权限/摘要/原重复规则 |
| MQ-12 | DB 模式提交后进程 kill、重启 | READY 可找回，未完成有调度记录或清楚失败原因 |
| MQ-13 | UI 刷新/离开/重进/多 runs/轮询失败 | 真实状态、无无限轮询、无自动重复提交，旧结果可见 |
| MQ-14 | QUEUED cancel 与 claim、RUNNING cancel 与最后发布竞争 | 只合法终态，无半批可见、不可复活 |
| MQ-15 | 两租户任务积压、同租户多任务 | DB 并发额度有效，查询/取消资源可用，无永久饥饿 |
| MQ-16 | 确定失败、暂时失败、耗尽重试 | 有限重试、checkpoint 保留、DEAD/告警/手工恢复授权 |
| MQ-17 | 新输入导入/旧已发布输入再算/旧案建案 | 发布前旧结果可见，未完成新批不能建案 |
| MQ-18 | broker unavailable，业务事务提交 | outbox PENDING、恢复后可投递，不丢任务 |
| MQ-19 | confirm ACK 前失败、NACK、mandatory return | 不误标 SENT，有界重试与告警 |
| MQ-20 | broker confirm 后标 SENT 前 kill | 同 event 重投，业务只完成一次 |
| MQ-21 | 完成事务后 ACK 前 kill，重复消息 | 已完成 no-op，resultDigest/行数/发布不变 |
| MQ-22 | 消息畸形/伪造 tenant/版本/dispatch/generation | 拒绝或旧代 no-op，不触发任意租户写入，DLQ 原因 |
| MQ-23 | 两 worker 同时收同 run、长 chunk | 有效执行权唯一，租约及 pool 不被错误抢占 |
| MQ-24 | 1200票第2块前后 kill、broker/DB 暂停与恢复 | 断点续算，无重复/漏行，摘要同完整计算 |
| MQ-25 | DLQ/Outbox DEAD、授权恢复与失效消息 | 受控恢复、有审计，不无限回放，旧 generation 无效 |
| MQ-26 | Broker 重启持久 volume/消费超时 | 可恢复调度，不宣称 exactly-once/HA |
| MQ-27 | db/rabbit 模式切换及 worker-only | 同一调度源，旧文档任务不重复启动，回滚对账 |
| MQ-28 | 原同步/DB async/Rabbit async 3轮混合压测 | 分别报告 submit、排队、计算、端到端、P95/错误/吞吐，历史60s未掩盖 |
| MQ-29 | 最终普通账号全流程及监控 | 状态/告警/权限/源事实、无 Redis 依赖、真实证据与 handoff |

## Redis（仅实际 GO 的子项）
| ID | 操作 | 断言 |
|---|---|---|
| RD-00 | SQL 采样与两 JVM 配额基线 | 两项独立 GO/NO-GO 有证据，未 GO 不开发 |
| RD-01 | 版本化 key 与已发布统计不可变证明 | 仅缓存完整 immutable statistics，旧 fallback 不缓存 |
| RD-02 | A/B 同名输入、伪造 run、撤权/缺 context | 每次 PG 授权，不通过缓存泄漏 |
| RD-03 | 新 run 排队/运行/失败/取消/完成 | 前四种旧发布保持；完成后新 key，不读陈旧指针 |
| RD-04 | 缓存值坏 JSON/超限/错误版本/tenant | miss+PG 正确返回，脱敏告警 |
| RD-05 | Redis timeout/down/restart/eviction | cache fail-open，PG 正确，无数据库写污染 |
| RD-06 | TTL 到期/并发热点 miss | 有界负载/等待，异常清理，不无限重试 |
| RD-07 | PG down 但 Redis hit | 不绕过授权或返回伪成功 |
| RD-08 | 真实3轮冷/热与旧版同负载 | 满足性能门槛或移除试验，额外授权 SQL 计入 |
| RD-09 | feature flag off、Compose 无 Redis | 原接口/业务可用，无多余组件强依赖 |
| RD-10 | 两进程共享150全局/5 session/20 IP | 精确计数、实际 fake model 调用数相等 |
| RD-11 | 4999/5000ms、同 session 并发 | 冷却原子，拒绝不扣其它额度 |
| RD-12 | UTC 日切、TTL、时钟偏差 | 原日重置语义、无客户端伪造时间 |
| RD-13 | 模型失败、Redis 脚本结果未知超时 | 模型失败仍计数；未知拒绝调用，不盲重试扣减 |
| RD-14 | Redis down/noeviction 写拒绝 | shared fail-closed；无每实例 fallback |
| RD-15 | Redis restart/数据丢失 | 证明额度未重置或阻断当日调用；不宣称强一致若无证据 |
| RD-16 | 原 PDF fallback/文本提取/人工录入/无 key | 原件与人工流程可用，未受保护路径不擅改额度 |
| RD-17 | IP/session 欺骗、key/log/metrics | 可信来源、无敏感 key/日志泄露、无高基数标签 |
| RD-18 | local/shared 切换、旧 SecurityBoundaryTest、回归 | 配额不会静默放宽，旧单实例语义通过 |
| RD-19 | 两 flag 独立、实际保留功能、报告 | 无收益分支清理，证据、风险、handoff |

## FINAL
| ID | 操作 | 断言 |
|---|---|---|
| FINAL-01 | Fresh/历史 V34 升级，真实运行角色 | 数据、RLS/FK、迁移、原件完整 |
| FINAL-02 | 最终构建全量/普通账号完整闭环 | 同构建证据，所有核心断言通过 |
| FINAL-03 | PG/MQ/Redis 组合故障 | 权威 DB、可靠恢复、cache/限流差异正确 |
| FINAL-04 | 性能对照与旧未达指标 | 原始样本、同口径、未达/未验不掩盖 |
| FINAL-05 | Compose/JVM/IDEA、回滚演练 | 可复现、无用户环境破坏、外部阻塞如实 |
| FINAL-06 | 交付 Git/证据/简历 | SHA 对应、真实指标、无秘密、无夸大技术 |
