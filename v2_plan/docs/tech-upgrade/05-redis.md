# S03 Redis 资源治理规格（P2，条件引入）

## 1 业务范围与前置
S02 已收口且用户另行授权。Redis 不能负责账本、核销金额、行锁、租户授权、发布指针、复算任务权威状态。只评估已发布不可变统计的重复查询，以及多实例共享模型配额。缓存与限流独立 feature flag，分别决定是否开发和保留。默认不开启；无 Redis 的原功能可运行。禁止为了简历引入 Redisson/分布式锁、全局 Spring Cache、缓存所有 GET、会话迁移、向量库或企业收费政策。

## 2 S03-A：需求与收益门禁（先无业务实现）
### 2.1 查询证据
阅读 ParcelRelationImportService.detail、ParcelRelationRepository.storedTotals/totals/usedContracts、发布 SQL/V23、所有 `audit_run.statistics` 写者。当前 `storedTotals` 已直接读取已完成统计 JSON，可能足够快；detail 还包含当前调整、重复复核、附件、案件等动态字段。禁止把整个 detail 或实时索赔余额缓存。确认统计是否真不可变：V23 只禁止完成状态/检查点/token 改写，不天然禁止所有 statistics 修改；通过源码写者清单、数据库约束和测试证明发布统计不变，若需要最小追加不可变保护必须独立迁移工作卡、兼容历史，并不得改计价。
- 采集已发布批次详情、统计 SQL 时间/次数、CPU/连接池、固定访问分布、热点重复率；隔离 DB 真实 1200票与10万票（若可执行），不同租户与冷/热批次；不要人为只访问同一 key 宣称真实收益。报告明确合成负载及假设。
- 对照直接读 storedTotals 的现有路径与合理 SQL/索引方案；Redis 只有在缓存实际可减少热点成本时试验。至少3轮同环境预热后，候选目标：热点查询 P95 降低≥20% 或相关数据库查询量降低≥50%，且完整接口错误率不增加、整体 P95 不明显退化（≤10%）、数据一致性全部通过。比例基于相同请求口径，额外授权/指针查询计入总 SQL 数；报告冷缓存和缓存命中分开。若未达到，删除试验业务代码/依赖（若限流另需 Redis 可保留公共依赖），记录 NOT_NEEDED/REJECTED，不制造命中率。

### 2.2 模型配额证据
查明 DemoQuota.acquire 所有调用者、ModelGateway.generate 所有调用者（含 InvoiceExtractionService、多次调用/重试、文档任务、demo），区分已受配额保护与未受保护路径。上传快照 DemoQuota 为 JVM synchronized，UTC 日总150、session5、IP20，session 冷却5秒。已有单实例可以保证当前额度，多实例会分别计数，须用两个 JVM/实例并行测试证明。不能在无权限时调用真实模型；使用确定性 fake gateway 记录实际尝试数。
- 默认 S03-C 仅替换现有 DemoQuota 已保护调用路径的计数实现，保持目前配额政策（不是所有 AI 路径自动变成企业 quota）。ModelGateway 层全局调用治理如果要覆盖新增场景，先给用户列出调用者、额度、失败响应、租户归属、匿名策略、重试计费口径；用户明确批准才扩展。禁止将任意请求头中的 IP/tenant/session 当可信身份。
- 缺少多实例需求或未验证共享预算问题时不引入 Redis 限流。若缓存与限流均不需要，则 S03 以有证据的不引入结论交付，不装 Redis 依赖。

A 交付 ADR（templates/04-decision）、采样报告、两项 GO/NO-GO、下一工作卡；commit `docs(redis): record cache and shared quota feasibility`。未获 GO 不执行对应批次。

## 3 S03-B：不可变统计缓存（仅 GO）
### 3.1 数据边界与 API
仅 `ParcelRelationRepository.storedTotals(tenant,run)` 返回的已经发布且完整、通过不可变证明的 statistics 子对象；旧 statistics 为空/解析异常或未完整的历史批次继续原 PG fallback `totals()`，不缓存 fallback。不得缓存 input head、published_run_id、合同现行状态、动态 usedContracts 详情、差额/可用索赔额、用户权限、退款流水、原件/AI 文本、整个 detail。原 JSON 类型、键、数字精度、BigDecimal 序列化不变；不使用 Java 原生对象反序列化。

授权链：每次请求先 `TenantAccess.current` 和 `TenantTransactions` 正常验证，PG 查询 input head 与真实 published_run_id、确认 run 属于同 tenant/input 且 COMPLETED（已有条件可证明则复用，不为缓存额外放宽）。只有这一步成功才查 Redis；跨租户/未授权与不存在同样拒绝，不根据 Redis key 允许访问。缓存服务不接收未经验证的 HTTP tenant/run。读取不可变数据可在事务外短连接执行 Redis（先明确授权与版本快照，再返回同版本；不改变原 detail 语义；如仍在事务内必须设置严格短超时并测试连接池占用）。禁止在长写事务访问 Redis。

Key 契约：`freight:summary:v1:<canonicalTenant>:<runUUID>`（tenant 不可含分隔歧义；建议编码/摘要，文档化；不放原件或人员信息）。值为 schemaVersion、tenant/run identity 与完整统计 JSON；反序列化后校验版本、身份、大小、字段完整、数字类型；错误/污染当 miss，告警脱敏且不得返回。缓存只读不可变版本，new run 发布后下次 PG 读取新指针自然使用新 key；旧结果在新 run 执行/失败/取消期间仍可读；不因未完成 run 写 key。旧 key TTL 自动回收，不需全库 scan/delete。若发布后统计可变未能保证不可变，停止本批而非只靠 TTL。

### 3.2 读取/回填、资源与降级
Cache-aside：验证身份/版本 → GET → 校验 hit → return；miss 读原 PG → 若成功且符合 cacheable 写入带 TTL → return。Redis 错误/超时/不可用或写失败直接用 PG，不能把查询标成业务失败；缓存故障不得污染 DB、阻塞批量复算。默认 TTL 建议300s + 0–60s 随机抖动，最大 value 建议64KiB（实际统计体量核对后调整），连接/命令超时建议100–200ms，有限 pool/连接并发；禁止无限重试。热点并发 miss 首先实测 PG 承受能力；必要时同实例有限 single-flight，所有等待有界、异常释放，不引入 Redis 分布式锁，禁止以锁作为权威。无须缓存不存在或越权结果。缓存 TTL 过期、驱逐、flush/重启后正确重建；不要将清空共享 Redis 作为正常恢复方案。

Redis 服务为 Compose 隔离 profile/独立网络，真实版本按官方兼容验证并锁定；使用 Boot 兼容 Spring Data Redis/Lettuce，依赖最小；密码/ACL 环境或 secret，生产不暴露 Redis 端口，限制内存与连接，缓存实例允许驱逐。指标 hit/miss/error/fallback/load duration/size，低基数，不用 tenant/run ID 作 metric label；日志只业务 ID 与原因码。缓存实例不能与需要 noeviction 的配额共享可驱逐内存策略；若两者均启用，优先独立 Redis 实例/配置，避免缓存驱逐导致额度重置。Redis 缓存无持久化要求，配额另见下节。

退出 RD-01～RD-09：真实 Redis + PG 两企业权限/撤权、版本切换、失败/取消旧版本、损坏值、Redis timeout/down/恢复/驱逐、并发 miss、同负载对照；无缓存模式原功能仍正常。满足门槛后 commit `feat(redis): cache immutable published run summaries`；未满足撤回本批试验，记录决策。

## 4 S03-C：多实例共享模型配额（仅 GO）
### 4.1 默认策略（不得无授权改额度）
保留 DemoQuota 原 `acquire(session,ip)` 业务语义：UTC 日总150次、每session 5次、每IP 20次、同 session 两次调用间隔至少5秒；每天 UTC 边界重置全部当日计数及冷却。检查现有调用者如何取得 session/IP 及空值行为；服务器受信来源，不能接受任意客户端 X-Forwarded-For，只有受控代理配置才可信。key 中用受控 HMAC/摘要或安全规范化，不记录原 IP/session ID，不将 session token 外泄。所有实际调用尝试按现有 quota.acquire 时点计数；拒绝不扣任何一项；已批准调用后上游失败仍计数（保持原逻辑），不自动退还而造成绕过。真实模型请求仍在 DB 事务之外，保留 ModelGateway 现有 timeout/Token/JSON/原文引用与人工复核。无密钥人工录入、离线 OCR、规则计算不应依赖 Redis 配额。

若用户随后明确要求企业级额度：另起 ADR，规定 enterpriseId 来自 TenantAccess、具体日/分钟额度、全局/企业/用户层关系、模型 retry 尝试定义、匿名和个人空间、429/人工录入政策、计费审计。不得将 150/5/20 随意套为企业付费额度。未批准时不得实现企业额度或在简历声称实现了企业级限流。

### 4.2 原子算法与一致性
一个 Redis Lua 脚本原子完成所有计数与冷却（不能 GET 后 Java 判断再 INCR，也不能分别扣减导致部分成功）。建议统一 hash tag `{modelquota}`，按 UTC day 的 key 保存全局、session、IP、冷却；可采用一个受限 hash 按日保存计数与 lastMillis，保证同槽；以 Redis TIME 为准计算 UTC 日与毫秒，处理午夜边界与 key 日一致性（客户端根据 Redis TIME 构建 day、脚本校验日并返回 RETRY_DAY，有限重试一次；或固定 key+原子轮换，设计需写 ADR）。全部条件检查成功后才 INCR/HSET 和更新 last；TTL 到下个 UTC 日边界加合理短清理缓冲，不能用滑动24h 改业务口径。计数上限、cooldown 精确5000ms；返回明确 ALLOWED/GLOBAL_LIMIT/SESSION_LIMIT/IP_LIMIT/COOLDOWN/UNAVAILABLE；客户端异常映射原中文错误及人工录入行为，不能对文本接口悄悄伪造成功。计数仅对实际获准调用，Redis 网络超时不确定是否已扣减时不得盲重试并重复扣；保守拒绝该次，记录原因，不发模型请求。若要自动重试，需要可信内部 requestId 与原子幂等保存，需单独测试。

共享配额启用时 Redis 故障 fail-closed：拒绝新的受保护模型调用、提示暂不可用；PDF 原件仍按原 catch/fallback 保存供人工录入，文本接口按原错误处理；不得各实例 fallback 本地 quota 而超额。单实例显式 local mode 保留原 DemoQuota，不能在 shared 模式运行时自动降级切换。配额 Redis 使用 noeviction、合理内存上限、持久化配置（AOF 等，说明崩溃可能损失窗口）；若无法证明重启不丢当日计数，则默认当日故障后拒绝调用直到可信恢复或 UTC 换日，不能宣称严格额度不丢。备份/恢复与启动 readiness 检查，禁止 FLUSHALL；Redis 数据丢失检测方案（例如 PG/持久控制标记记录当日 quota epoch；若检测不到丢失必须公开限制并阻塞严格共享额度验收）。默认不新增 PG 业务账本；若需要控制标记最小迁移须独立工作卡。不要宣称 Redis 计数是正式计费流水。

### 4.3 测试、观测与提交
真实 Redis，两独立应用 JVM/容器（fake model）共用配额，固定 UTC 日；并发 151+ 次使用不同 session/IP 验证全局恰150获准；独立 session 用例限5，IP限20，冷却5000ms（边界 4999/5000），拒绝不改变其它计数；同session 并发最多1通过；日切清零；模型失败仍扣；网络 timeout（确认不会发真实调用）、服务下线/重启/内存拒绝、错误配置、共享模式切换安全、隐私 key 与日志、人工录入流程。测试时钟可控但不得让生产客户端自行提交任意时间；真实 Redis TIME 的跨日测试可用隔离脚本测试适配器/明确受控时钟，附真实 TTL 与实际原子并发验证。原 `SecurityBoundaryTest.quotaHasCooldownSessionIpGlobalAndUtcReset` 继续覆盖 local mode；新增 shared integration，不删旧测试。指标允许/拒绝按原因与场景、redis unavailable、调用尝试数，不用 IP/session/tenant 作 metric labels。

退出 RD-10～RD-18、BASE、无密钥离线原业务；commit `feat(redis): enforce shared model call quotas`。若真实需求不足则记录不做，不得空提交。

## 5 S03-D 交付
核查每个 flag 的 default/local/shared 行为、Compose 启动/故障/回退、依赖树、配置样例无真实凭据；清理没有收益的试验分支、表与未使用代码（不得编辑已应用迁移）；报告对照指标与已知限制。缓存与配额独立关闭，关闭不会改变 DB 账本；shared quota 关闭的切换需明确用户授权和实例停止/额度恢复策略，不能故障自动切。交接 S03，列出实际保留技术（可能无 Redis）、未引入原因，commit `docs(redis): close measured resource governance acceptance`，停止。
