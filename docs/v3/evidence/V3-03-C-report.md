# V3-03-C 报告：宿主接 identity、authority 转发与访问入口

日期：2026-12-26。分支 `v3/microservices`，base `abbdd50`（工作区含 03-A/B 未提交改动）。授权：用户原文“现在授权完整执行 V3-03，V3-04,V3-05阶段开发，全部完成后停止”，含三阶段全部批次与门禁后本地提交；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。本批改 `legacy-host`（身份调用点与测试）、新增 `services/gateway`、根 `pom.xml` 聚合与 V3 文档；未改 V1～V51 历史迁移、未改 identity 业务语义（仅补齐 `space/resolve` 空角色解析）、未触碰 8086/8087 用户实例。

## 1. 交付

| 交付 | 路径 | 说明 |
|---|---|---|
| 身份端口 | `security/IdentityDirectory`、`IdentityUnavailableException`、`IdentityDeniedException` | 认证/空间复核/目录读写唯一入口；不可达与拒绝分离，调用方按 503/403 处理 |
| HTTP 客户端 | `security/HttpIdentityDirectory` | 签名信封（与 identity 校验同串）、连接/响应/总时限 ≤3 s、不缓存授权、未配置即关闭 |
| 请求绑定 | `security/IdentityContext`、`TenantContext(+platformRole)` | 请求/事务/后台绑定已解析租户；`TenantDataSource` 连接期不再查询身份表 |
| 登录与重验 | `security/SecurityConfiguration` | `AuthenticationProvider` 委托 identity 认证（宿主不取哈希）；每请求 `space/resolve` 重验并重建组织权限；个人空间校验平台角色仍在则保留；失败 401/403、失联 503 |
| 事务复核 | `security/TenantAccess`、`TenantTransactions` | 复核在取得连接前完成（不持连接做外部调用）；角色变化/移除/停用 → `AccessDenied` 回滚 |
| 业务读取 | `ingestion/AuditStore`、`WorkspaceRepository`、`dispute/CaseRepository`、`contract/ContractRepository` | 空间/角色来自已验证上下文；企业名与平台用户列表改 identity 目录（失败只降级该字段） |
| 目录写 | `RegistrationApplicationService`、`OrganizationApplicationService` | 注册/建企业/邀请/接受/移除/启停全部经 identity API（带幂等键），宿主只保留本地动作审计 |
| 过渡 authority | `authority/IdentityAuthority`、`InternalIdentityController` | 原样转发已签名信封到 identity；路径与字段不变，宿主不再自行裁决 |
| 访问入口 | `services/gateway` | 最长前缀路由（宿主/`/document`/`/identity`）、2 s 连接/15 s 响应、502/504、流式上传下载与 64 MiB 上限、`/health` 与 `/health/upstreams` 分区 |
| 测试适配 | `src/test/.../support/EmbeddedIdentityDirectory` | 仅测试作用域：按契约语义读宿主测试库（SECURITY DEFINER 读、space 绑定写），生产实现只有 HTTP |

## 2. 关键实现决定（技术细节，不改产品语义）

- **登录委托**：删除宿主 `UserDetailsService`（原直读 `audit_login`），改为 `AuthenticationProvider` 调 identity `authenticate`；口令校验只在 identity 内发生，宿主 UserDetails 口令为空占位。
- **个人空间权限**：每请求重验时，个人空间要求会话中仍含 `ROLE_<platformRole>`，否则清会话 403（保留原“角色变化强制重登”行为）；企业空间按 identity 返回的成员角色重建权限。
- **角色即时生效**：`space/resolve` 新增“企业空间可空角色”的解析（契约 §3.3 已补），带角色时角色不一致返回 409，使在途事务随 `revalidate` 失败回滚。
- **连接期不查身份**：`TenantDataSource` 只接受线程绑定；已认证会话只接受与本人一致的绑定，后台 worker 绑定（无 actor）不得切换已认证会话；无绑定且已认证直接拒绝。
- **后台领取**：identity 不可达时 `DocumentTaskWorker` 记录并暂停领取（任务保持排队），撤权仍按 `AUTHORIZATION_REVOKED` 取消。
- **跨服务非原子边界**：宿主本地审计与 identity 写入不共享事务；注册/企业/邀请/成员/启停均生成幂等键，identity 拒绝时不写业务事实。平台启停先写本地审计再调 identity，identity 拒绝则请求报错并保留尝试审计。
- **用户名规则**：按 identity 库函数提前校验 `[a-zA-Z0-9_]{3,32}`；注册页提示同步为英文字母/数字/下划线（03-B 已记录宿主原正则允许汉字而库函数拒绝，未放宽）。
- **authority 转发**：document 只需把 `DOCUMENT_AUTHORITY_URL` 指向 identity 基址；宿主兼容端点保留为透明代理，03-D 决定是否退役。

## 3. 实际执行与证据

证据根：`reports/v3-microservices/V3-03/C/<UTC>/`（Git 忽略）。

| 动作 | 命令/方式 | 结果 |
|---|---|---|
| 全量门禁 | `.\mvnw.cmd -B -o clean verify "-Daudit.testcontainers=true"`（`DOCKER_HOST=tcp://127.0.0.1:2375` 本批 TCP→npipe relay） | 见 §4 |
| 多进程矩阵 | `work/v3-microservices/C/multiprocess.ps1`：identity(8098)+宿主(8116)+gateway(8099)，独立容器 `audit-v3-03-c-pg`(55443)、独立库 `identity_v3_03_c` | 见 §5 |
| 浏览器 | `work/v3-microservices/C/browser-org.mjs`（经 gateway 8099） | 见 §5 |

测试分母（legacy-host）：192 个方法（8 skipped 为 live/模型用例）；新增 `HttpIdentityDirectoryTest`(5)、`IdentityAuthorityProxyTest`(3)、gateway `GatewayRoutingTest`(5)；更新受影响断言见 §6。

## 4. 门禁结果

| 目标 | 结果 |
|---|---|
| `mvn -B clean verify "-Daudit.testcontainers=true"`（5 模块，含 §5.3 两处修复后的源码树） | **BUILD SUCCESS**；测试 244 个方法，0 失败、0 错误、8 跳过（live/真实模型用例按环境跳过） |
| 分层 | legacy-host 192（0/0/8）、document-service 33、identity-service 14、gateway 5 |
| 本批新增测试 | `HttpIdentityDirectoryTest` 5（签名同串/拒绝码/失联 503/幂等键/解析映射）、`IdentityAuthorityProxyTest` 3（原文转发/拒绝状态与原因/不可达与未配置 503）、`GatewayRoutingTest` 5（前缀路由与剥离/流式上传下载/502 与 504/健康分区/绝对跳转改写为入口地址） |
| 证据 | `reports/v3-microservices/V3-03/C/20261226T185121Z/verify.log`（最终源码树）；前一次同源树外改动前的记录 `20261226T171347Z/verify.log`；全部测试使用 Testcontainers 新建隔离 PostgreSQL，容器结束即删除 |

## 5. 多进程与浏览器证据

隔离环境：容器 `audit-v3-03-c-pg`（55443，标签 `audit.scope=r4-isolated`）；宿主库 `audit_v3_03_c`（schema 已迁移 V1～V51）、identity 库 `identity_v3_03_c`、document 库 `document_v3_03_c`；宿主运行账号 `c03_runtime`（非 owner，仅有 public 表/序列/函数授权），identity 进程因库隔离另以 owner 启动并显式 `IDENTITY_DB_ALLOW_OWNER=true`。四进程：identity 8098、宿主 8116、document 8097、gateway 8099；全部业务请求经 gateway（8099）。

证据根：`reports/v3-microservices/V3-03/C/20261226T183331Z/`（`matrix.json`、`browser/browser.json`、各进程 stdout/stderr、`multiprocess.log`）。

### 5.1 权限矩阵（`matrix.json`，全部符合预期）

| 场景 | 期望 | 实测 |
|---|---|---|
| gateway 健康与上游分区 | 自身 UP，三上游 configured/up 真实 | `UP`，host/document/identity 均 `up=true` |
| `/document/actuator/health` 经 gateway | 200 | 200 |
| 普通账号登录（经 gateway） | 200 | 200 |
| 建企业并切换 | 成功 | `org:28094e5f…`，`switch=true` |
| 他人账号接受邀请加入 | 成功 | `join=org:28094e5f…` |
| 成员被移除后业务请求 | 403 | 403 |
| 管理员降级为 VIEWER 后邀请 | 403 | 403 |
| 账号被停用后业务请求 | 403 | 403 |
| 重新登录（账号恢复后） | 200 | 200（`relogin`/`afterRelogin` 均 200） |
| identity 停机：业务请求 | 503 | 503 |
| identity 停机：登录 | 503（不冒称凭据错误） | 503 |
| identity 停机：gateway 自身 | 200（入口不因单上游宕而挂） | 200，`identity.up=false` |
| identity 恢复后业务请求 | 200 | 200 |
| Basic 兼容（宿主旧客户端） | 200 | 200 |

### 5.2 普通多角色浏览器（`browser/browser.json`，`browserExit=0`）

经 gateway 8099，三名真实注册账号，Playwright 全 UI 流程，`errors=[]`，9 项检查通过：邀请码生成、错投他人 400、邀请码复用 400、切换后 CSRF 轮换、角色边界（LOGISTICS 不能邀请）、同企业管理员可见成员导入的数据集、其他企业不可见该数据集、未授权切换他企业 403、移除成员后该账号业务请求 403。

### 5.3 本批在验收中暴露并修复的两处问题（白名单外，按“失败断言→调用链→必要性→最小范围→补测”处理）

| 问题 | 失败断言 | 调用链 | 最小修复 | 补测 |
|---|---|---|---|---|
| 企业页表单提交全部 403 | 浏览器 `创建并切换` 后停留个人空间；直连复现 `POST /api/organizations/create` 403，而同一令牌用 `_csrf` 参数（urlencoded）/`X-CSRF-TOKEN` 头均 200 | `workspace.js` 企业页 `onsubmit` 用 `new FormData(form)` 发 multipart → `CsrfFilter` 在过滤器阶段读不到 multipart 部件里的 `_csrf` → 403（`/register` 等 urlencoded 表单不受影响） | 仅改该提交处：`Content-Type: x-www-form-urlencoded` + `X-CSRF-TOKEN` 头，与文件已有 `send()` 一致 | 浏览器套件 9 项全过；矩阵创建/切换/邀请/加入结果不变 |
| 经 gateway 的跳转回到上游端口 | 浏览器点击导入后地址变为 `http://127.0.0.1:8116/tasks?run=…`（内部端口暴露） | 上游 302 `Location` 为绝对地址，`GatewayProxy` 原样回传 | `GatewayProxy` 仅对 `Location` 做入口改写（`origin + 路由前缀`），其余响应头/正文不变 | 新增 `GatewayRoutingTest.rewritesAbsoluteRedirectsToEntryAddress`（302 + 入口地址），gateway 5/5 通过；矩阵与浏览器复跑全过 |

Java 的 `HttpClient` 禁止覆盖 `Host` 头，故未采用“透传入口 Host”方案；改写 `Location` 只影响跳转地址，不改变上游看到的请求。两处改动均在 `git status` 中属本批范围，已纳入门禁复跑。


## 6. 受影响测试与口径变化

| 测试 | 变化 | 原因 |
|---|---|---|
| `TenantDatabaseTest` | 显式 `IdentityContext.open(...)` 绑定；已认证无绑定断言改为拒绝；撤权改用 `TenantAccess.current()` | 连接期不再查身份表 |
| `WorkspaceRepositoryTest` / `MyBatisPersistenceTest` / 各 `*ParityTest` / `CaseWorkflowTest` / `DocumentTaskTest` / `Reconciliation*Test` | 测试 `login()` 统一绑定已解析租户并在结束清理；MyBatis 断言“worker 提示不能切换已认证会话”改为拒绝 | 同上 |
| `ApplicationFlowTest` | 企业邀请/切换/移除改走 identity 适配；注册用户名改 ASCII 并新增非 ASCII 拒绝断言；`store.space()` 无绑定必须拒绝 | 用户名规则由 identity 唯一裁决 |
| `authority/DocumentAuthorityTest` | 删除（逻辑已迁 identity，B 已覆盖 24 动作矩阵） | 替换为 `IdentityAuthorityProxyTest` 覆盖转发/拒绝/失联 |
| `TenantDatabaseTest` 运行账号 | 仍验证 runtime 角色非 super/bypass、RLS、复合键、跨租户写入拒绝 | 不变量未变 |

## 7. 未执行与保持 OPEN

- 未切换身份单写者、未停宿主 seed/`app_user` 直写、未撤 `RuntimeDatabaseProvisioner` 身份函数授权、未退役 authority 兼容端点（均属 03-D）。
- 未 push/merge/tag/release/部署用户实例/真实外发/付费调用；未触碰用户 8086/8087、`local-runtime/pg-password.txt`。
- AUTH 产品语义保持 OPEN：撤权即时性承诺、强制重登、OIDC/身份产品、维护窗口长度均未改；本批为“下一校验点生效”。
- 已知限制：每请求一次 `space/resolve`；企业工作台额外一次目录读取（企业名/用户列表），失败只降级该字段。宿主本地审计与 identity 写入之间存在跨服务非原子窗口，靠幂等键与失败不写事实收敛。

## 8. 下一动作

V3-03-D：停宿主 seed 与旧直写/旁路、撤身份函数授权、authority 兼容端点退役决策、回退演练、全回归、交接与逐文件本地提交。
