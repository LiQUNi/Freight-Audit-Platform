# V3-03-A 报告：AUTH 重核、组件兼容与身份切换窗口

日期：2026-12-26。分支 `v3/microservices`，base `abbdd50`（工作区开工干净）。授权：用户原文“现在授权完整执行 V3-03，V3-04,V3-05阶段开发，全部完成后停止”，含三阶段全部批次与门禁后本地提交；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。本批只交付设计与文档，未改 Java/POM/配置/迁移/脚本/测试，未启动进程或容器。

## 1. 组件与兼容核实

| 检查 | 实际命令/来源 | 结果 |
|---|---|---|
| JDK | `java -version` | `21.0.11 LTS`，不升级 |
| Spring Boot | `.\mvnw.cmd -B -o -pl legacy-host dependency:list` | `spring-boot:4.1.3` |
| Spring Security | 同上 | `spring-security-core/config/web:7.1.3`（现有依赖，无新增组件） |
| 密码哈希 | `V1`/`V2`/`V10` 迁移与 `SecurityConfiguration` | `app_user.password_hash` 由 `BCryptPasswordEncoder` 写入；`audit_register_account` 只接受 `$2a/$2b/$2y$` 60 字符；迁移原样复制 |
| 身份目录函数 | `V10__identity_directory.sql` | 8 个 SECURITY DEFINER 函数 + 4 张表 RLS 策略；`V50` 已有 `identity_revocation_epoch` |
| 会话/CSRF/Basic | `SecurityConfiguration` | 表单登录 `/login`、`httpBasic`、CSRF（`/internal/**` 忽略）、切企业后 `HttpSessionCsrfTokenRepository.saveToken` |
| 内部信封 | `IdentityAuthority` + `identity-action-verification` 1.0 | 02-B 已实现签名/时效/nonce/受众/动作；03 只换提供方，不改字段 |

结论：不引入 OIDC/JWT、会话存储或新中间件；identity 服务沿用 Web MVC + JDBC + Flyway + PostgreSQL + Spring Security（BCrypt）。

## 2. 设计交付与冻结内容

- [ADR-002 §V3-03-A](../decisions/ADR-002-identity-transition.md)：方案 A（identity 提供 verify + 目录/认证 API，浏览器 Session 留宿主）选定并记录拒绝理由；组件实测；撤权顺序与校验时点；迁移窗口、会话处理与写后回退；明确产品语义（撤权即时性、强制重登、OIDC、维护窗口）**仍 OPEN 且本阶段不改**。
- [identity-directory-and-session](../contracts/identity-directory-and-session.md)：认证委托、空间解析、注册/企业/邀请/成员内部 API、错误码、幂等、浏览器会话与访问入口边界、健康分区与故障反例。
- [contracts/README](../contracts/README.md)：契约清单新增 03 行。
- [migration §6.2](../migration.md)：身份复制、逐项对账、隔离切换窗口 6 步、会话处理、写后回退与停用判据。
- [工作卡](V3-03-A-work-card.md)：授权、范围、断言映射与停点。

## 3. 宿主身份直读/直写调用点清单（03-C/D 收口范围）

静态检索 `audit_login|audit_identity_space|audit_member_role|audit_register_account|audit_account_invitable|app_user|membership|organization|invitation` 的实际结果：

| 类型 | 位置 | 现行为 | 03 处理 |
|---|---|---|---|
| 读 | `security/SecurityConfiguration.java:22` | `audit_login` 取密码哈希/角色/启用 | 改为 identity `authenticate`，宿主不取哈希 |
| 读 | `security/SecurityConfiguration.java:62` | 每请求 `app_user.role/enabled` 重验 | identity `space/resolve` 或 `verify` |
| 读 | `security/SecurityConfiguration.java:72` | 每请求 `membership` 校验当前企业 | 同上 |
| 读 | `security/TenantAccess.java:17,26,33,42` | `audit_identity_space`/`audit_login` 每次事务重验 | identity `space/resolve` + 本地 ThreadLocal 租户 |
| 读 | `security/TenantDataSource.java:35` | 每个新连接首语句查 `audit_identity_space` 设 RLS 上下文 | 改用已解析租户（ThreadLocal），连接期不再查身份表 |
| 读 | `ingestion/AuditStore.java:29,31` | `membership`+`app_user` 解析 space | identity 解析结果/租户上下文 |
| 读 | `ingestion/WorkspaceRepository.java:26,50,62` | `app_user` 角色、`organization.name`、用户列表 | identity 目录 API |
| 读 | `dispute/CaseRepository.java:567` | `app_user` 角色 | identity 目录 API/verify 结果 |
| 读 | `contract/ContractRepository.java:38` | `audit_login` 角色 | identity verify 结果 |
| 写 | `security/RegistrationApplicationService.java:45` | `audit_register_account` | identity `accounts` API |
| 写 | `security/OrganizationApplicationService.java:39-40,61,68-77,83-85` | 直写 `organization/membership/invitation` | identity 目录 API |
| 写 | `security/SecurityConfiguration.java:38-43` | seed `app_user` | 03-D 停用（迁移后由 identity 引导） |
| 授权 | `authority/IdentityAuthority.java` + `InternalIdentityController` | 单体 authority | 03-C 迁 identity，宿主保留兼容代理或退役 |
| 权限 | `security/RuntimeDatabaseProvisioner.java:49-51` | 授予身份函数执行权 | 随身份表迁出；宿主运行账号不再需要 |

## 4. 未执行与保持 OPEN

- 未改任何代码、POM、配置、迁移、脚本、测试；未启动应用/容器；未运行数据库迁移；未部署。
- AUTH 产品语义保持 OPEN：撤权即时性承诺、强制重登、OIDC/身份产品、维护窗口长度。本阶段实现只保持现状语义（下一校验点生效），未弱化。
- FIN 不涉及。

## 5. 文档检查

执行只读链接/空白检查（新增与修改的 V3 文档）：

```powershell
$files = @('docs/v3/ledger.md','docs/v3/migration.md','docs/v3/contracts/README.md','docs/v3/contracts/identity-directory-and-session.md','docs/v3/decisions/ADR-002-identity-transition.md','docs/v3/evidence/V3-03-A-work-card.md','docs/v3/evidence/V3-03-A-report.md')
$issues=@()
foreach($f in $files){
  $t=[IO.File]::ReadAllText($f)
  if(-not $t.EndsWith([string][char]10) -or $t -match '(?m)[ \t]+$'){$issues+="Whitespace: $f"}
  foreach($m in [regex]::Matches($t,'\[[^\]]+\]\((?<p>[^)]+)\)')){
    $p=($m.Groups['p'].Value.Trim('<','>') -split '#')[0]
    if($p -match '^(https?://|mailto:|#)'){continue}
    if(-not (Test-Path -LiteralPath (Join-Path (Split-Path $f) $p))){$issues+="Link: $f -> $p"}
  }
}
$issues
```

结果：新增/修改文档 0 问题（exit 0）。同批修正三处因 V3-02 模块化产生的失效路径（`baseline.md`、`V3-00-B-report.md` 的源码链接前缀改为 `legacy-host/src/...`；`handoff/V3-02.md` 的报告链接改为 `../evidence/...`）。全量 `docs/v3` 复查仅余已登记基线缺口 2 处（`baseline.md`、`invariants.md` 指向已不存在的 `../12-领域模型状态与业务不变量.md`），非本阶段引入，仍待文档批次决定。另核对：`V3-03-01`～`09` 编号未新增/未重定义；新契约引用 `identity-action-verification` 1.0 字段一致；未把设计冻结标为 PASS。

## 6. 下一动作

V3-03-A 设计冻结完成，进入 V3-03-B：创建 `services/identity-service`（独立 Boot 应用、Flyway V1、身份表/RLS/函数/撤权序号、运行账号检查、verify/authenticate/目录 API），隔离复制旧身份并逐项对账，补注册/登录/邀请/撤权测试。
