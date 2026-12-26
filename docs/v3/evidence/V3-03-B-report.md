# V3-03-B 报告：identity 服务与隔离身份复制

日期：2026-12-26。分支 `v3/microservices`，base `abbdd50`（工作区含 03-A 文档改动，未提交）。授权：用户原文“现在授权完整执行 V3-03，V3-04,V3-05阶段开发，全部完成后停止”，含三阶段全部批次与门禁后本地提交；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。本批只新建 `services/identity-service`、根聚合 module（03-A 已加）、本域迁移/配置/测试与文档，未改 `legacy-host`、`services/document-service`、V1～V51 历史迁移或用户实例。

## 1. 交付

| 交付 | 路径 | 说明 |
|---|---|---|
| 独立应用 | `services/identity-service/pom.xml`、`IdentityServiceApplication` | Boot 4.1.3 / Java 21，Web MVC + JDBC + Flyway + PostgreSQL + Spring Security Crypto；不引入 OIDC/会话存储/新中间件 |
| 独立迁移 V1 | `src/main/resources/db/migration/V1__identity_schema.sql` | `app_user/organization/membership/invitation/identity_revocation_epoch/identity_idempotency/audit_event`；8 个 SECURITY DEFINER 身份函数与同语义 RLS；`audit_event` FORCE RLS；无业务表、无跨域 FK |
| 动作复核 | `authority/IdentityAuthority` | 01 冻结 24 动作清单；`DOCUMENT_PROCESS` 仅 document、`DOCUMENT_EXTRACT` 仅 legacy-host；响应新增 `platformRole`；撤权序号按 actor 单调 |
| 目录权威 | `directory/IdentityDirectory` | authenticate / space resolve / 注册 / 企业 / 邀请 / 接受 / 移除 / 平台用户；写操作同事务写目录行与本地 `audit_event`，密码 BCrypt 不落响应 |
| 内部 API | `web/InternalIdentityController`、`security/*` | 签名信封（HMAC-SHA256、≤30 s、±5 s、nonce 字段、调用方白名单）；写操作幂等；稳定 `code`/`reasonCode` |
| 配置 | `application.properties` | 端口 8098、`IDENTITY_DB_*`、`IDENTITY_INTERNAL_SECRET`、调用方白名单、`identity.database-allow-owner=false` 默认 |
| 测试 | `src/test/java/**` 14 个方法 | 见 §3 |

## 2. 关键实现决定（均为技术细节，不改产品语义）

- **动作名**：目录 API 使用 `IDENTITY_*` 动作（空空间），与 verify 共用签名串；`verify` 只接受 01 冻结的 24 个业务动作。已补记到 [identity-directory-and-session](../contracts/identity-directory-and-session.md) §3.4。
- **用户名**：按现有库函数 `audit_register_account` 的 `[a-zA-Z0-9_]{3,32}` 提前校验。原宿主 Java 正则允许汉字但库函数会拒绝；identity 只是把同一事实提前为 400，没有新增可用字符或放宽策略。
- **幂等**：`identity_idempotency` 与业务写同事务；同 `idempotencyKey` + 同 `requestDigest` 返回既有 JSON，不同摘要 409。`requestDigest` 由调用方按冻结签名串计算，identity 不重算请求体。
- **认证失败**：返回 200 + `decision=DENY`（`BAD_CREDENTIALS`/`ACCOUNT_DISABLED`），与契约 §3.2 一致，由宿主映射原登录失败页；verify/space resolve 的失败仍用对应 HTTP 状态。
- **本地审计**：identity 只写自己的 `audit_event`（按 space 隔离、FORCE RLS）；宿主历史业务审计保留在宿主只读，不复制、不双写；迁移对账只覆盖身份表与撤权水位。
- **迁移工具**：03-B 只在测试内实现“源/目标 JDBC 行复制 + 逐项对账”，源库按 V1/V2/V3/V10/V50 身份子集最小复刻；03-D 演练沿用同一复制顺序与对账口径。

## 3. 实际执行与证据

证据根：`reports/v3-microservices/V3-03/B/20261226T152447Z/`（Git 忽略）。

| 动作 | 命令/方式 | 结果 |
|---|---|---|
| 编译 | `.\mvnw.cmd -B -pl services/identity-service test-compile` | BUILD SUCCESS |
| 模块门禁 | `.\mvnw.cmd -B -pl services/identity-service clean verify "-Daudit.testcontainers=true"`（`DOCKER_HOST=tcp://127.0.0.1:2375` 经本批已知 TCP→npipe relay） | BUILD SUCCESS；`Tests run: 14, Failures: 0, Errors: 0, Skipped: 0`；产物 `target/identity-service-1.0.0.jar`；日志 `verify.log` |
| 独立启动（owner 拒绝） | `java -jar identity-service-1.0.0.jar`，`IDENTITY_DB_USER=postgres`、`allow-owner=false` | Flyway 迁移 V1 成功；`DatabaseRoleCheck` 以 `IllegalStateException` 拒绝 superuser owner，exit 1；`owner-rejected.log` |
| 独立启动（runtime） | 新建隔离容器 `v3-03b-identity-pg`（`postgres:16-alpine`、`127.0.0.1:55442`、label `v3-03-b`、独立库 `identity`、一次性测试口令仅命令行传入）；创建 `identity_app`（non-super/non-bypass）并授权；`IDENTITY_FLYWAY_ENABLED=false` 启动 | `/actuator/health` = `UP`；日志 `identity 运行账号 identity_app 通过隔离检查`、`Tomcat started on port 8098`；`startup.log`、`startup-check.txt` |
| 环境还原 | 停止 8098 应用进程；`docker rm -f v3-03b-identity-pg` | 容器与进程已删除；未触碰 8086/8087、55435、用户运行库与卷 |

测试分母与覆盖：

| 测试类 | 方法数 | 覆盖验收 |
|---|---|---|
| `IdentitySchemaTest` | 5 | 03-01/05：fresh 迁移 7 表、RLS/FORCE、8 个 definer 函数、无业务表；runtime 非 super/bypass/owner；无 actor 时 0 行；审计租户隔离；幂等键唯一 |
| `IdentityApiTest` | 6 | 03-01/02/04：注册/个人空间/重复不覆盖/短密码；认证成功、错密码、未知账号、禁用；企业/邀请/单次接受/过期/非 MANAGER/移除 MANAGER 守卫/移除后 verify 拒绝；平台管理员列表与启停、跨空间授权拒绝；24 动作白名单、角色变化、调用方/动作错配、未知调用方、篡改签名、过期信封、撤权与禁用；space resolve 个人/企业/错角色/禁用 |
| `IdentityMigrationCopyTest` | 3 | 03-01/08 预演：5 张身份表行数与内容摘要 0 差异、BCrypt 原串可校验；enabled/role/成员/邀请分组分布、个人空间、孤儿 0、epoch 水位延续；目标库无业务表、本地审计可写 |

复制对账口径与 [migration §6.2](../migration.md) 一致：账号/成员/邀请行数、`enabled`/`role` 分布、个人空间 `user:<name>`、哈希格式与非空、邀请未使用/已使用/过期、成员与企业创建者孤儿 0、撤权水位。

## 4. 未执行与保持 OPEN

- 未改宿主登录/注册/组织入口（03-C），未改 document 的 `DOCUMENT_AUTHORITY_URL`（03-C），未新建网关（03-C），未切换身份单写者或停 seed（03-D）。
- 未 push/merge/tag/release/部署用户实例/真实外发/付费调用；未触碰用户 8086/8087 实例及数据库。
- AUTH 产品语义保持 OPEN：撤权即时性承诺、强制重登、OIDC/身份产品、维护窗口长度均未改；本批保持“下一校验点生效”的现有语义。
- 已知技术限制：幂等并发竞态在唯一键冲突时回读既有结果；若先到请求尚未提交，返回 409 提示重试，不产生重复业务行（账号/邀请/成员均有自然唯一约束）。

## 5. 下一动作

V3-03-C：宿主 `SecurityConfiguration`/`TenantAccess`/`TenantDataSource`/`AuditStore`/`WorkspaceRepository`/`CaseRepository`/`ContractRepository` 与注册/组织入口改接 identity API；document 只改 authority 地址；新建 `services/gateway`（路由/超时/502-504/下载流式/分上游健康）；补多角色浏览器与撤权竞态/失联/轮换故障证据。
