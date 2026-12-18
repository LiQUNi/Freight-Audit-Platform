# S03-C 多实例共享模型配额报告

- 批次 / 状态：S03-C / READY_TO_COMMIT（提交后补录真实 SHA 转 PASSED）
- 授权：用户本次明确授权完整 S03；按 `05-redis.md` §4 与 `handoff/S03-A-decision.md`（共享配额 GO，仅替换现有 DemoQuota 已保护路径计数，保持原政策）执行。
- base HEAD：`ad883fd0bd961418ced8c7fde7b6756c42023575`（`main`）；用户已有 `AGENTS.md` 与 `docs/v2_plan` 其他迁移未提交，全部保护未暂存。
- 被测 JAR：`target/freight-audit-platform-1.0.0.jar` SHA256 `9B0825B74A3352E05ED0D796ADBC17FDA9DC716D813B190EAB14E00FA64B5B49`。
- 隔离环境：PG `audit-r4-preview-pg`（r4-isolated，127.0.0.1:55441，runtime 非 owner/super/bypass）；Redis `freight-audit-s03c-redis`（label `s03-isolated`，127.0.0.1:56379，独立 volume `freight-audit-s03c-redis-data`，AOF everysec→实际 `--appendfsync always`、`--maxmemory 64mb`、`--maxmemory-policy noeviction`、requirepass 仅存 ignored `work/`）；真实 JVM 8099/8100/8101/8102/8103；确定性本地 fake gateway 127.0.0.1:18080；未使用真实外部模型；未触碰用户 8086/8087。
- 证据：`reports/tech-upgrade/S03-C/20261218120608/`（`quota/acceptance.json`、`test-results/verify.log`、`test-results/surefire/`、`dependency-tree.txt`、`summary.md`、`commands.txt`、`artifacts.sha256`）；迁移工作卡 `handoff/S03-C-control-marker-work-card.md`。

## 1 实现（最小变更）
- 依赖：`pom.xml` 新增 Boot 4.1.3 BOM 管理的 `spring-boot-starter-data-redis:4.1.3` → `spring-boot-data-redis:4.1.3` / `spring-data-redis:4.1.3` / `lettuce-core:7.5.2.RELEASE`（`dependency-tree.txt`）。未引入 Redisson/缓存/会话/企业额度。
- 配置：`application.properties` 新增 `audit.quota.mode=${MODEL_QUOTA_MODE:local}`（默认 local 原 DemoQuota；shared 显式启用）、`audit.quota.key-secret=${MODEL_QUOTA_KEY_SECRET:}`（HMAC 密钥，shared 必填 ≥16 字符）、`spring.data.redis.*`（host/port/password/timeout=200ms/connect-timeout=200ms/client-name，无真实凭据）、关闭 Redis 仓储与 actuator Redis 健康指示器（避免 local 模式依赖 Redis）。
- `security/SharedQuotaStore.java`：单一 hash key `freight:{modelquota}`；Lua 核心 `redis/quota-core.lua` + 生产包装 `redis.call('TIME')`；生产脚本不接受客户端时间（ARGV[11] 仅供测试包装，生产忽略并在测试中验证）；`CONFIG GET maxmemory-policy/appendonly` readiness 检查；`TIME` 读取；HMAC-SHA256 摘要 session/IP；单 key 原子脚本。
- `security/SharedModelQuota.java`：每次 `acquire` 先做 readiness 检查（Redis 可达、noeviction、AOF=yes、密钥有效），失败 fail-closed 返回 `UNAVAILABLE/MISCONFIGURED`；按 Redis TIME 计算 UTC 日号，PG 控制标记 `audit_quota_day(day,epoch)` 以 `insert ... on conflict do nothing` 区分当日首调用者（creator）与后续实例；仅 creator 可初始化/轮换 Redis 当日 hash，非 creator 遇到缺失/epoch 不符返回 `DATA_LOST`（有限 5×30ms 重试仅针对并发初始化竞争，非网络超时盲重试）并阻断当日；`RETRY_DAY` 重新读取时间最多重试一次；Redis 异常/超时映射 `UNAVAILABLE`、置 readiness=degraded、不重试不重复扣；脚本固定 UTC 日 150 / session 5 / IP 20 / 冷却 5000ms / TTL 到次日 UTC 边界 + 3600s 缓冲；拒绝在写入前返回，不扣计数/不更新 last。
- `security/DemoQuota.java`：保持 `DemoQuota(Clock)` 构造与原 local 算法/错误文案/顺序不变；Spring 构造支持 `local|shared`（非法值启动失败），shared 委托并统一异常映射：`GLOBAL_LIMIT/SESSION_LIMIT/IP_LIMIT`→`今日模型额度已用完`、`COOLDOWN`→`请间隔5秒后再调用`、`UNAVAILABLE/DATA_LOST/MISCONFIGURED/RETRY_DAY`→`模型配额服务暂不可用，请稍后重试或人工录入`；Micrometer 计数器 `audit.quota.calls{mode,outcome,reason}`（低基数，无 IP/session/tenant/space）；未改变受保护路径集合（仍为 `AuditApplicationService` 四处与 `ContractExtractionApplicationService.candidate`）。
- `AuditApplicationService.health()` 追加 `quota`（local/ready/degraded/misconfigured）与 `quota_mode`（local/shared）；DB/调度/模型状态语义不变。
- 迁移 V49（独立工作卡 `handoff/S03-C-control-marker-work-card.md`）：新增全局控制表 `audit_quota_day(day date primary key, epoch text not null check(16..64), created_at timestamptz)`，启用并强制 RLS（全局策略 using/with check true），不新增业务账本/租户/用户/IP/session 列，不改 V1～V48；隔离原库 V48→V49 升级成功并重新 bootstrap 授权 runtime（非 owner/super/bypass）；新库由 Testcontainers Flyway 全量迁移验证。
- 测试更新说明：`MixedPersistencePerformanceTest` 原两条“Redis/Lettuce 类不存在”断言与 S03 明确授权引入 Redis（仅共享配额）冲突；保留 MyBatis 无二级缓存、S01 读仓库无 JDBC 第二路径等业务断言，改为断言 S01 读仓库源码不引用 `org.springframework.data.redis`/`io.lettuce`。未放宽任何业务/资金/安全断言，变更依据 ADR-S03-01。
- 新增测试 `SharedModelQuotaIntegrationTest`（真实 Testcontainers PostgreSQL 16 + Redis 7，9 用例）：V49 强制 RLS/权限/无敏感列；两实例并发 151 次全局恰 150；session 5 / IP 20 / 冷却 4999 拒 5000 允且拒绝不扣减；同 session 并发恰 1 通过；UTC 日切/TTL/RETRY_DAY；Redis 数据丢失当日阻断次日恢复；错误策略/短密钥/非法模式 fail-closed；生产脚本 Redis TIME 不受客户端时间影响且 RETRY_DAY 无扣减；HMAC 摘要与 hash 字段无原 IP/session；DemoQuota 错误文案与低基数指标。

## 2 验证结果
- 全量 `.\mvnw.cmd -B verify -Daudit.testcontainers=true`：**Tests run: 162, Failures: 0, Errors: 0, Skipped: 8；BUILD SUCCESS**（原 152 + 新 9 + 1 新增生产时间用例 = 162；8 个既有 LIVE/留出等跳过项保持不变）。日志 `test-results/verify.log`，surefire `test-results/surefire/`。
- 真实两 JVM 验收 `node scripts/accept-s03c-quota.mjs`（exit 0，`quota/acceptance.json`；同版本重复运行通过）：
  - 启动：两实例 `quota=ready/quota_mode=shared/model_available=true`；V49 maxVersion=49，runtime 对 `audit_quota_day` 有 select/insert 且非 super/bypass。
  - RD-10 全局：160 并发（不同 session + 不同真实 loopback 源 IP 127.0.0.2..161，跨 8099/8100）→ 150×200、10×400 `今日模型额度已用完`，fake model 实际调用 150，Redis total=150，PG 当日控制行 1；hash 字段 453 个均无原始 IP/session。
  - RD-10 IP：21 个不同 session（跨两实例、同一真实 IP 127.0.0.1）+ 每请求伪造不同 `X-Forwarded-For` → 20×200、1×400，fake model 20，Redis total=20（证明跨实例共享且不信任转发头）。
  - RD-11 冷却（HTTP 真实时间）：同 session 立即二次 400 `请间隔5秒后再调用`（fake 仍 1，total 1）；5.15s 后 200（fake 2，total 2）。精确 4999/5000、同 session 并发恰 1 由真实 Redis 集成测试证明。
  - RD-12 日切/TTL/时钟：真实 Redis 集成测试控制时间：23:59:59 允许，TTL≈3601（到次日边界+3600 缓冲）；跨日同 session 立即允许且 total 重置、PG 新行；RETRY_DAY 不扣减；生产脚本忽略客户端提交毫秒、`last` 取 Redis TIME。
  - RD-13 模型失败仍计数：fake 500 → 首次非 200，fake 1，total=1；随后同 session 立即 400 冷却且 fake 不增。Redis 超时（`CLIENT PAUSE 1500 ALL`，timeout 200ms）→ 400 `模型配额服务暂不可用，请稍后重试或人工录入`，fake 0，超时后 total=0（无重复扣），恢复后 200/fake 1。
  - RD-14 故障 fail-closed：Redis stop → 两实例均 400 暂不可用，fake 0，health status=healthy/quota=degraded（无本地回落）；start 后 quota=ready，恢复调用 200/fake 1。错误策略 `allkeys-lru` → 400 暂不可用、health quota=misconfigured、fake 0；恢复 noeviction 后 200/fake 1。`appendonly no` → 400 暂不可用、fake 不增；恢复 yes 后 ready。`maxmemory 100kb`（noeviction OOM）→ 400 暂不可用，恢复 64mb 后 200；被拒绝调用不增加 total（保持 2）。
  - RD-15 重启/数据丢失：3 次允许后 `docker restart` Redis（AOF+volume）→ total 仍 3、day/epoch 不变、aof_enabled=1；下一调用 200，total=4，fake=4。删除当日 hash → 两实例均 400 暂不可用、fake 0、hash 不重建（PG 控制标记检测丢失并阻断当日）；次日恢复由真实 Redis 集成测试证明。
  - RD-16 原功能/人工：配额不可用时 `/api/extract` 文本 400 暂不可用（不伪造成功）；合同 PDF 上传 `/api/tariffs/extract-file` 返回 200 与 `自动提取失败，原件已保留，请人工填写费率`，候选已保存且 `/source` 字节 SHA 与原 PDF 一致，fake 0；local 模式 + 不可达 Redis 端口 + 无模型密钥仍健康启动（quota=local/model_available=false），`/api/extract` 返回 503 `请配置 DEEPSEEK_API_KEY 后使用模型功能`，不出现配额不可用。
  - RD-17 隐私/指标：`/actuator/prometheus` 暴露 `audit_quota_calls_total{mode,outcome,reason}`，含 allowed/COOLDOWN，标签无 ip/session/tenant/space；Redis hash 字段为 day/epoch/total/s:HMAC/ip:HMAC/last:HMAC；应用日志不含原始 session ID。
  - RD-18 配置/切换：shared 缺密钥（空）启动后 health quota=misconfigured，受保护调用 400 暂不可用/fake 0；非法 `audit.quota.mode=bogus` 启动 exit 1 且日志含 `audit.quota.mode`；local 模式旧 `SecurityBoundaryTest` 通过；共享不自动切 local。

## 3 已知限制与边界
- 未实现缓存（S03-B NOT_NEEDED，ADR-S03-01）；无缓存开关/分支/依赖残留，配额开关 `audit.quota.mode` 独立。
- 共享模式需要 Redis 持久化（AOF/volume）+ noeviction + 所有实例共享同一 `MODEL_QUOTA_KEY_SECRET`；若 Redis 禁用 `CONFIG GET`、策略/AOF 不满足或密钥缺失，按 fail-closed 拒绝受保护调用（不会自动降级 local）。
- Redis 数据丢失检测依赖 PG 控制表 `audit_quota_day`；检测到丢失/epoch 不符时当日阻断，不宣称严格额度不丢；可信恢复或 UTC 换日方可恢复。网络超时保守拒绝且可能已扣一次（不盲重试/不重复扣）。
- 会话计数/冷却仍基于单实例服务器会话；未引入会话迁移或共享会话存储；多实例全局/IP 共享计数已生效。未实现企业级额度/收费政策。
- 共享模式每次 `acquire` 做 readiness 检查（INFO+CONFIG GET），模型调用本身稀少（UTC 日 ≤150），但 Redis 命令数略增；无生产真实模型/压测结论。
- 验收脚本临时替换隔离合成租户密码哈希已恢复；隔离库新增少量合成用户/抽取/候选行；Redis 隔离容器保留在 `s03-isolated`（专用 volume，未触碰用户资源）。

## 4 回滚与下一步
- 回退边界：默认 local 即原行为；共享关闭需停止所有 web/worker 实例后显式改 `MODEL_QUOTA_MODE=local` 重启，禁止故障时自动切；保留 `audit_quota_day` 表与 Redis AOF volume 不删，不执行 FLUSHALL；回退前备份 PG 控制表与 Redis AOF/volume。
- 提交：`feat(redis): enforce shared model call quotas`（实现+测试+脚本+本报告/工作卡/台账）；实际 SHA 由台账补录。下一步 S03-D 收口（Compose/部署/回退/浏览器/文档与阶段交接）。
