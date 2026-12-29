# 02 MyBatis 目标架构与事务/RLS

仅设计。以每个服务各自 Spring 管理 DataSource、事务管理器、SqlSessionFactory、SqlSessionTemplate 为单位；Service/Repository 仍负责业务验证与边界，Mapper 接口及 XML 仅持久化。禁止跨服务共享会话、直连远端库、在 Mapper 中重做业务状态机。符合 V3 data-ownership、FIN/AUTH ADR。

## 1. 事务连接是核心

实际 A、D、L/security/TenantDatabaseConfiguration 用 BeanPostProcessor 包装名为 dataSource 的 bean 为 TenantDataSource；TenantDataSource.scoped 的代理在 prepareStatement/prepareCall/createStatement 前 initialize，若 autoCommit=true 就改 false 并拥有事务，在 close 时 commit，异常处理/复位；Spring 已关闭 autoCommit 时不拥有事务。A、D/TenantTransactions.execute 使用 TransactionTemplate、setReadOnly，以及 A 的 REPEATABLE_READ、execution timeout；A/D/TenantScope（F 同名）独立 wrapper 直接 set_config；F 无同名代理。I/IdentityDirectory 用 TransactionTemplate，权限函数与普通业务 scope 不同。L/TenantTransactions 包含旧身份校验。现有 audit MyBatisPersistenceConfiguration 显式 setDataSource，legacy 同模式；三服务还没有该配置。源码未显式声明具体 DataSourceTransactionManager/JdbcTransactionManager bean（注入 PlatformTransactionManager）；Boot 自动装配运行类型、代理 identity、Batch manager 选择是待验证项，不能说已测同连接。

推荐：
1. 原样保持现有 TransactionTemplate 边界、传播、隔离、timeout、只读；后续若实际需要显式 manager，可选 JdbcTransactionManager（含提交回滚的 SQL 异常翻译）或保留现有同等 DataSourceTransactionManager。不得另造业务 manager 导致不同 resource key。确认 Batch metadata 仍使用正确 manager。
2. 配置 SqlSessionFactoryBean 与同一个包装后 dataSource，SpringManagedTransactionFactory，SqlSessionTemplate；注入 Mapper，不 openSession/commit/rollback/close、不手取 rawConnection。测试 ApplicationContext bean identity（同一个对象/事务 resource）、pg_backend_pid、txid_current_if_assigned/txid_current；同一事务多个 Mapper 以及过渡 JDBC/Mapper 同连接；多线程不同连接。单条 mapper 在无 Spring 事务时可能自动提交，不能作为多 SQL 事务容器。
3. 保留代理作为过渡安全兜底，但必须先验证非 Spring 事务的自动提交、close-commit、异常翻译和 MyBatis transaction 判断相容；业务写统一明确 scope，不依赖代理隐式事务。代理不应在 mapper 写失败时悄悄提交其他变更。删除代理是独立安全专项，不能第一批直接删除。
4. 事务开始以后、第一条业务 SQL 以前，调用 TenantContextMapper.bind(space, actor)：select set_config('audit.tenant', #{space}, true), set_config('audit.actor', #{actor}, true)。返回 DTO 或精确两个列；useCache=false、flushCache=true，必要 affectData=true 以标识副作用（依锁定 core 版本验证）。保留 statement_timeout/idle_in_transaction_session_timeout 设置。不能事务外 set_config 然后再开事务、不能 false/session 级 SET、不能直接信任请求或 MQ tenant。身份服务系统函数和系统 recovery 是窄权限独立入口，不能硬塞任意租户。
5. default REQUIRED 嵌套必须同 tenant/actor，检测不一致直接拒绝；REQUIRES_NEW 必须在新连接绑定并恢复外层（没有授权改变现有传播）；禁止异步线程共享外层 session。IdentityContext.with finally 恢复，ReconciliationDispatchWorker.executeClaim finally clear；在 listener、异常、拒绝任务、取消路径检查。set_config local 在 commit/rollback 后恢复原值；若已有 session 级污染则可能恢复为污染值，因此禁止 session 级设置，验证空/NULL 语义及连接池复用。
6. SQL 显式 space/同租户复合 join 仍保留；历史 RLS-only 语句逐项标注不借迁移随意改变查询契约，补条件需独立等价测试。禁用二级缓存、localCacheScope STATEMENT；锁读/副作用函数不可命中 cache。避免 cache 绕过 RLS、权限撤销、锁与新状态查询。
7. RuntimeDatabaseGuard.requireRuntimeRole、四服务 DatabaseRoleCheck、RuntimeDatabaseProvisioner.grantRuntime：运行账号非 owner/superuser/BYPASSRLS/高权限成员，检查 allow-owner 默认 false，bootstrap/Migration 专用账号不得用于请求。实际运行账号/继承/函数 EXECUTE/表 owner 仅后续隔离数据库验证。PG SECURITY DEFINER 必须保留最小用途和 search_path/授权：audit V2、V4；document V1/V2/V3；identity V1；不把系统枚举函数迁成直接全租户查询。RLS policy 的 USING/WITH CHECK、NULL/空值默认拒绝及 FORCE RLS 按各迁移实测。

## 2. SQL 替换规则（对应 01 标记）

| 现有操作 | MyBatis 实现 | 等价约束 |
|---|---|---|
| queryForList/query/queryForMap/queryForObject | select + DTO/显式 resultMap，Map 兼容边界 | Spring JdbcTemplate map 单行无结果会抛错、Mapper selectOne 无结果 null；多行/空值/空 List 约定、列名、Number/UUID/OffsetDateTime、BigDecimal、bytea、JSONB 精度保持。 |
| update/insert/delete | int 返回实际行数，XML 对应言明动作 | 不用 boolean 吞 CAS；保持 on conflict do nothing 返回 0 分支、唯一约束、WHERE space/状态/版本。 |
| 动态 SQL | if/choose/where/trim/foreach，预编译 #{param}；排序和列名经固定 choose 白名单 | 空集合明确返回空或拒绝，不能扩大至全表；避免用户输入 ${}，保留分页稳定顺序、escape、count 与过滤一致。 |
| FOR UPDATE/SHARE、SKIP LOCKED | select 原句，cache disabled，在原事务 | 不提高默认隔离来替代锁，锁序/timeout/无结果保持；事务提交前不释放。 |
| RETURNING | XML select affectData="true" flushCache="true" useCache="false" 映射原返回对象 | MyBatis 3.5.12 起 affectData，先确认实际 core 版本；UPDATE RETURNING 不能拆 update+select 或用 generatedKeys 替代多列 CAS；0/1/多行语义显式。 |
| 批量 | 默认 SIMPLE executor + XML foreach 多值 VALUES 或 INSERT SELECT/UNNEST，必要时批量 mapper/ExecutorType.BATCH | 不逐条 SIMPLE；同一 chunk 内分 SQL 子批，不分事务；限制参数数、字节大小、内存；检查重复键、返回计数、驱动 rewrite、顺序和空集合。 |
| JDBC createArrayOf/unnest 配对 | 专用 UUID[]/text[] TypeHandler（框架适配层使用 JDBC 类型 API）或等价 VALUES JOIN | 两个数组位置配对、重复配对、NULL/类型/数组释放；不改成两个 IN。 |
| setBinaryStream/getBinaryStream | MyBatis TypeHandler/ResultHandler，或经测量的 bytea 映射 | 原件、图片长度/哈希一致；在事务内消费流、关闭、受限内存；不可仅为消 JDBC 把大文件全部读入 byte[]。 |
| JSONB、CTE、DISTINCT ON、LATERAL、interval、clock_timestamp、函数/trigger | 保留 SQL 原生形式；绑定 cast/OTHER、显式 alias/resultMap | 不改成 Java 批量筛选、多个 SQL、应用时间；select 调用写函数标 affectData/flushCache/useCache，void 返回用专门 mapper 验证副作用。 |

例（仅示意，实际参数/SQL 以 01 和原方法为准）：A/ParcelRelationRepository.claim 的 UPDATE audit_run SET ... fencing_token=fencing_token+1 ... RETURNING fencing_token,chunk_offset,total_units,input_manifest->>'digest'；使用 <select id="claimRun" affectData="true" flushCache="true" useCache="false" resultMap="runClaim">，不要改变 predicate。commitChunk 原句用 <update> 返回 int，必须 1；先 batchExpected/Assessments/Findings，再 checkpoint；失败抛 FencingLost 触发整个 500 chunk rollback。SQL 子批 flush 不等于 commit。若选择 BATCH，SqlSessionTemplate 不能同事务随意在 SIMPLE 与 BATCH 间切换；BATCH 更新返回特殊占位值，需 flush 后核验 BatchResult/失败行，关键 CAS/RETURNING 应保留 SIMPLE 可立即判断；推荐集合 SQL 优先。

## 3. 异常与回滚

SqlSessionTemplate 由 MyBatis-Spring 翻译 SQL 异常成 DataAccessException；SQLSTATE/cause 保留。检查唯一冲突 23505、FK 23503、check 23514、序列化/死锁 40001/40P01、锁超时 55P03、statement timeout 57014、连接异常 08、自定义 P0206。原 catch/retry/业务 HTTP 映射保持，不能把异常统一 return false/空 List。TransactionTemplate 内 RuntimeException 透出，受检异常按现状包装（I/O UncheckedIOException）；若原 catch 后需回滚，显式 setRollbackOnly 并测试，不吞掉 rollback-only。PG 事务内 SQL 错后 aborted，除原有 savepoint 等语义不得继续。保持审计 event/outbox 同事务、后续独立失败标记事务、外部 HTTP/模型不移入大事务。

## 4. 基础设施例外

业务 SQL 可由 MyBatis 覆盖；MyBatis 本身经过 JDBC driver，不存在消灭 java.sql 依赖的目标。DataSource/连接池/事务管理、UuidTypeHandler 与新数组/流 adapter、Flyway、Batch JDBC metadata、获授权的 DDL/probe 可保留；RuntimeDatabaseProvisioner 明确避免 SQL 日志打印密码，不迁成带动态密码的 XML。若一定取消 direct JDBC 基础设施，需要另行批准方案，保留最小白名单并加静态检查。现行 mapper 不应改变 Spring Batch JobRepository/JobOperator 和 role 启动条件。

官方参考（核对设计原则，锁定版本仍待后续验证）：
- https://mybatis.org/spring/transactions.html
- https://mybatis.org/spring/sqlsession.html
- https://mybatis.org/mybatis-3/sqlmap-xml.html
- https://www.postgresql.org/docs/current/functions-admin.html
- https://www.postgresql.org/docs/current/ddl-rowsecurity.html
- https://www.postgresql.org/docs/current/explicit-locking.html
