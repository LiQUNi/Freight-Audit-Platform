# S01 MyBatis 混合持久层实施规格（P0）

## 1 业务目标、非目标与交付边界
案件列表、详情、合同版本列表查询存在多表关联、Map 映射和新增筛选维护成本。MyBatis 负责只读查询、动态条件及显式 DTO；Spring JDBC 保留批量写入、财务一致性、锁定、复算、检查点、源单据与权限目录。不是用 MyBatis 替换所有 JDBC，也不承诺天然提速。此阶段不得新增 MQ/Redis、拆服务、更换 DB、修改计费/合同/案件状态机、改造历史 QueueRepository/AuditStore、迁移 eligible 的复杂索赔计算。数据库结构默认不变；只有独立证据表明索引必要才开专门工作卡并获授权。

## 2 S01-A0：兼容性与持久层安全基础
### 2.1 操作顺序
- 阅读实际 pom、Boot 自动配置、TenantDatabaseConfiguration/TenantDataSource/TenantTransactions/RuntimeDatabaseGuard、测试构造器。核对 MyBatis-Spring 与 Boot 4.1.3 官方兼容版本/正式发布及 Maven 可解析性，保存来源和 dependency:tree；只引入必要 starter/集成组件，不锁猜测版本，不自行升级或降级已有依赖。保留 Boot BOM；依赖冲突分析必须实际构建。
- 建立明确 Mapper 扫描包（例如 dispute.mapper、contract.mapper）、XML resource 路径、SqlSessionTemplate；不扫描全项目 Repository，不添加第二业务 DataSource。确认 MyBatis 所用 Environment DataSource 与 JdbcTemplate 的包装实例、Spring 事务管理器绑定一致；用 SpringManagedTransactionFactory，不手动 openSession/commit/close，不从底层 unwrap 获取连接。现有 migration owner 连接不能被业务 Mapper 使用。
- 业务查询从 Repository/Service 进入，必须经过已验证 TenantContext 与 TenantTransactions.read/readSnapshot。切换时不要把事务边界移到 Controller 或仅加 @Transactional 替代现有租户验证。禁止从 HTTP 参数直接传 space。即使 SQL 有显式 space，RLS 仍必需。Mapper 只能 SELECT；XML 不使用 `${}`，禁用多语句输入。二级缓存明确关闭，无 `<cache>`/`cache-ref`；一级缓存 STATEMENT，防止同一事务内 JDBC 更新后的旧结果；不得使用跨事务缓存 DTO。禁止引入另一个租户插件/分页插件掩盖安全问题。
- 重点检验 TenantDataSource 的惰性初始化、autoCommit/close 及线程 ThreadLocal 恢复。Spring 事务内 pg_backend_pid、current_setting('audit.tenant',true)、audit.actor 与真实角色必须一致。若发现包装连接在异常 close 时存在提交风险，先隔离复现，只在本批安全断言确实失败且最小修复不改变其它事务语义时修改；不得直接删代理或改为全局 set_config(...,false)。
- 新增集成测试直接走真实配置的 Spring Bean 和真实 PG runtime role。现有 `CaseWorkflowTest`、`ContractWorkflowTest`、`ContractRepositoryTest` 直接 new Repository；修改依赖注入后更新测试装配使其使用真实 Mapper，不保留只供测试使用的生产 JDBC 分支，不以 mock 证明持久层正确。可在 test 目录保留旧 SQL oracle，禁止生产双查询。

### 2.2 退出与提交
MB-00～MB-06（09 矩阵）、原离线全量及普通账号 smoke/相关全链路，实际 Bean/连接与依赖树证据齐全。A0 不迁移业务查询，集成测试可使用 test-only probe mapper 或实际即将迁移的 SQL 进行安全验证；禁止在生产留无调用空 Mapper。若 A0 不能独立满足业务使用价值，可与 A1 联合验收，台账预先记录。commit `build(mybatis): configure tenant-safe mixed persistence`。

## 3 S01-A1：案件读模型等价迁移
### 3.1 精确入口
`web/Cases` GET /api/cases 与 /api/cases/{id} → CaseApplicationService.cases/detail → CaseRepository.cases/detail。现有返回 List<Map>/Map；保留 API 无参数响应、字段、null、时间与数值表现。`eligible(input,offset,limit)` 分页的是 `parcel_shipment_revision` 运单，不是 assessment；本阶段完全保留它的 SQL、available 算法和页面调用，不把它当新案件分页。`caseSql()` 仍为 `lockCase` 服务，保留 FOR UPDATE OF c 与写路径。`create/update/submit/returnCase/approve/reopenApproval/register/cancel/decision/payment/reverse/close`、role/actions 权限和告警不能迁移或改写。

### 3.2 SQL 与 DTO 契约
新增 CaseQueryMapper（类名可按现有约定）、CaseListRow、CaseDetailRow、CaseAllocationRow、RefundEntryRow、显示适配器。采用显式 ResultMap/构造器映射，UUID、BigDecimal、Long/Integer、Boolean、与原 JDBC 时间兼容的类型；null 字段不可用 primitive 偷换默认值。SQL 列别名与映射逐项登记。原 JSON 采用 Map 及 SNAKE_CASE 全局策略，Map key 的 camelCase 字段需保留原样，不能直接序列化 DTO 后猜测兼容性。

列表必有 id,status,case_source,version,updated_at,title,created_by,submitted_by,tracking_snapshot,tracking_id,run_id,claim,currency,accepted,rejected,decision_reference,paid,allocations。保留 `coalesce(c.claim_amount,s.recoverable,0)`、currency fallback、旧 `shipment_result` 的 space/run/tracking 关联、carrier_decision 与 refund_entry 净和（含负数冲销），allocations 只统计非 RELEASED。禁止用 join refund_entry 直接聚合导致案件/分配乘法放大。详情原 `caseSql` 另有 returned_reason,approved_by/at,registered_at/reference,closed_at,close_reason,reopened_at/reopen_reason；allocations 子查询保留 confirmed_difference、charge_line、carrier_statement、最新 charge_revision lateral、parcel_shipment；entries 保留 reversal_of 和 reversed exists；所有 join 含 space。

`decorate` 语义固定：claim/paid 为 BigDecimal；remaining = (accepted 非 null ? accepted : claim) - paid；不能 max(0) 改历史输出；pendingReceipt 仅 accepted null 且 REGISTERED；tracking 优先 tracking_snapshot 非 null，否则 tracking_id；仅 DISPUTE_SENT 加 statusLabel=REGISTERED（其它状态不得无条件输出 null）。actions 仍由 Service 原逻辑按 role、case_source、status、自审判断生成。DTO 不直接作为命令授权依据。详情不存在的旧 JDBC queryForMap 异常与 MyBatis null 不同，按 S00 实测 HTTP code/body 适配，不把不存在与越权区分泄露。详情查询次数固定 3（主记录、分配、流水；身份/角色查询单独计数），无每行额外查询；原 `read` 隔离级别维持，不借机修改并发快照语义。

### 3.3 迁移办法
先在 test oracle 中运行旧 SQL 与新 Mapper 于同一固定数据，归一化仅限驱动时间序列化差异且记录，不能丢弃任何业务字段。覆盖旧案/关系案、无决定、有决定认可0、正负流水、冲销、释放 allocation、缺失 legacy join、未知 ID、A/B。列表时间相同的旧顺序未定义：对无筛选旧 API 只要求主排序及同时间组成员等价；不要声称原 SQL 次序唯一。新分页明确增加 id tie-breaker。保留旧 `caseSql` 写路径，移除被迁移的生产列表/详情 JDBC SQL（不双跑）。允许仅最小依赖调整及读模型文件，无 migration。

退出 MB-07～MB-11、案件完整审批/核销/冲销、全量离线、普通账号浏览器；commit `refactor(mybatis): migrate case list and detail read models`。

## 4 S01-A2：案件筛选、分页与用户入口
### 4.1 新 API（独立兼容路径）
保留 GET /api/cases 无参数旧数组和 GET /api/cases/{id}，新增 GET /api/cases/search。响应 `{items, total, offset, limit}`（精确字段名；items 保持旧 list item 形状）。默认 offset=0,limit=25，limit 1–200，offset 非负 int；拒绝溢出/非法数字、未知 enum、反向日期、长度越界；明确 HTTP 400，复用 ErrorAdvice；无结果 items=[]/total=0；offset 超末尾 items=[]、total 仍为总数。请求不得传 space、actor、role 或动态列名。禁止修改原 GET 默认返回量或把旧数组替换成 envelope。

允许筛选合同如下（固定，无业务来源的不加入）：
| 参数 | 类型/范围 | SQL 语义 |
|---|---|---|
| status | 可选单一，V19 与现有 Java 状态全集；按实际约束列出 | `c.status = #{status}`，不是 statusLabel；旧 DISPUTE_SENT 如需显示为登记保留原映射，不能把它偷偷并入状态条件 |
| source | LEGACY/RELATION | c.case_source 精确匹配 |
| tracking | trim 后 1–120 字符，空视无筛选 | 对 coalesce(tracking_snapshot,tracking_id) 字面包含，不改变现有 tracking 显示 fallback |
| q | trim 后 1–120 字符 | title 字面包含；不搜索合同原件/身份证明等隐私字段 |
| updatedFrom/updatedTo | ISO LocalDate，起止日期含端；固定 UTC | >= from 00:00Z 且 < to+1 day 00:00Z；溢出拒绝 |

不加承运商、金额筛选：旧案不一定有可统一映射的承运商；若未来需要先定义跨新旧案语义。模糊搜索使用明确 `ESCAPE` 与绑定参数，对 `%` `_` `\` 转义，大小写规则明确（建议 PostgreSQL ILIKE，测试中文及 ASCII）。所有谓词用 `<sql>` 片段复用；list/count 同一过滤口径，不在 Java 对分页后结果过滤。count 用真实案件行数而不是 joined 子记录数。`order by c.updated_at desc,c.id desc`；同一 `TenantTransactions.readSnapshot` 中执行 count 和 list，保留 REPEATABLE READ，不能嵌入既有不同隔离事务导致语义假定。分页性能有独立基线；无自动分页插件。

### 4.2 UI
`workspace.js casesPage` 接 search 结果，中文表单（状态、来源、运单、标题、时间）与重置/前后页/总数；URL 保留合法筛选参数或明确状态恢复，筛选改变 offset=0。选择案件使用原 detail API，不受当前筛选页影响；深链接 `/cases?case=` 和提交后刷新仍可正常打开，禁止自动选另一个案子。对用户输入与返回值使用现有 esc/enc，错误提示复用，不改变原按钮权限。普通用户可筛选、翻页、清空、空页、建案后打开、核销后刷新。测试越权直接 API，不仅看按钮隐藏。

退出 MB-12～MB-16 与原全部相关流程；commit `feat(mybatis): add case filters and stable pagination`。

## 5 S01-B：合同版本列表与筛选
`TariffController` GET /api/tariffs → TariffApplicationService.list → ContractRepository.list。迁移 list，新增 ContractVersionQueryMapper/ContractVersionRow/查询条件对象。保留 id,terms（JSONB ::text 字符串，不变成对象）,status,revision_no,supersedes_id,published_at,published_by,withdrawn_at,author,candidate_id,route,service,currency,submitted_at,reviewed_at,return_reason,source_filename,parse_status,evidence_required,previous_terms（::text 或 null）,previous_revision,evidence_reviewed。后者 EXISTS 当前 version 与 terms_snapshot 等值，不能以存在任意旧证据替代；candidate、previous join 均含 space。原排序 start_date desc,revision_no desc,id 保持。DTO 可内部额外字段仅筛选，不得漏/新增旧接口 JSON 字段。

保留 GET /api/tariffs 原数组。新增 GET /api/tariffs/search，响应 envelope/分页/非法处理与案件一致，排序固定 start_date DESC,revision_no DESC,id ASC。筛选 carrier（精确、现有编号格式）、contract（精确、1–80）、status（DRAFT/IN_REVIEW/RETURNED/PUBLISHED/WITHDRAWN/REVISED，以当前约束核对）、effectiveOn ISO date（start_date<=date 且 end_date>=date，不自动限定 PUBLISHED；UI 文案为“合同有效期包含日期”，而非“当前可计价”）、route/service/currency 非必要不加。所有条件相与，list/count 同 snapshot，参数绑定。

普通账号 `workspace.js tariffs` 增加版本筛选和翻页，确保原 versions 数组参与的 `versions.find`、修订、证据和附件按钮不因分页错绑；用于合同业务选择的完整已发布候选不能用当前筛选页替代。如原页面某功能需要完整列表，保留该独立原查询/最小详情读取，不为方便把全量列表每次和分页一起取（性能数据分别记录）。保留证据复核、草稿、修订、送审、退回、复核、发布、撤回、原件、附件，现有合同匹配/费率计算仍走 JDBC。合同重叠期 advisory lock、状态、证据一致性、权限不可改。`reviewDetails`/candidate/attachments/document task 不迁移。

测试至少两个合同、多修订、无 candidate、证据 required 但未复核、当前/过期证据、withdrawn、等于边界日期、交叉租户、旧接口兼容。退出 MB-17～MB-20、全量与真实普通账号合同工作流；commit `feat(mybatis): migrate and filter contract version queries`。

## 6 S01-C：收口与安全回归
执行 09 中全部 MB 项及 BASE 全量。关键测试：同连接 pg_backend_pid、租户/actor；JDBC insert/update→Mapper read→JDBC 更新→Mapper 再读→人为异常→另事务真实行数不变；commit 路径另事务可读；连接池 size1 A/B/无上下文/回滚/异常/切换 actor；多线程交叉租户；非 owner SQL 直查与 composite FK；权限撤销已登录旧 session；后台线程有/无 worker；Mapper 无 tenant 时不能返回数据；跨租户 ID 响应与不存在等价；确保原业务行锁与核销并发仍成立。测试记录完整真实证据而非只 assert mock。

性能：同数据同查询形状旧 JDBC/new Mapper，至少3轮、独立预热与分位数；建议 P95 劣化不超过10%，原适用门槛不降低；如超过查 SQL plan/SQL count/DTO 转换成本，优化当前查询后复测，不能用新分页对比旧全量宣布加速。查询维护收益用实际动态条件复用、映射字段显式化与减少生产手工 SQL 拼接/Map 读取的 diff 证明，不设强制代码行数目标。保留旧测试 oracle 仅测试目录；无多余配置/无未使用 Mapper/无二级缓存/无生产双查询。生成 handoff/S01.md、证据索引、更新台账；有实质修改 commit `test(mybatis): close mixed persistence acceptance`。阶段停止，不进入 MQ。
