# ADR-002：首次拆分的身份桥与撤权协议

状态：OPEN（撤权/重登等产品语义未变更，未获新批准）；V3-01-C 的技术协议已冻结，作为 02 的实现依据，逐字段契约见 [Identity/ActionVerification](../contracts/identity-action-verification.md)。规划期未选择/安装身份组件，未批准改变撤权或角色含义。

## 实际问题

SecurityConfiguration 按请求重读 app_user/membership，TenantAccess/TenantTransactions 通过 audit_identity_space 验证空间与角色；后台也重验发起者。document 拆出后不能继续拿原库账号查询这些表，identity 又要到03才独立。

## 必须解决

1. 02 由现单体 authority、03 由 identity 提供同一最小内部身份/动作验证；定义服务身份、可信 actor/space 传递、用户与服务双重权限。浏览器只能提交资源选择，不自证权限。
2. 保留 Session/CSRF/旧入口；明确原 Basic 客户端如何兼容。若选 OIDC/JWT 或成熟身份组件，核实实际 Boot/AI 环境兼容、密码迁移及本地可运行性，不自行造认证协议。
3. 精确定义校验时点：提交/下载、后台领取、候选交付、正式确认、块提交/结果发布，以及撤权完成与在途提交的先后语义。不能仅写“每次查一次远程接口”就宣称跨库事务级即时撤权。
4. 定义可验证的授权/撤销协议，包括动作范围、版本/有效期、失联、重放、竞态及关闭行为；远程调用不包在无界长事务。若需要授权票据/保护窗口，必须明确撤权等待/屏障或等价机制，且不得自行弱化用户可见撤权承诺。
5. 请求间切企业、角色变化、禁用、个人空间、后台用户已撤权、authority宕机和恢复都需真实多进程测试。受保护操作在无法验证时拒绝，不回落 stale grants。

## 可执行接续

V3-01-C 在授权后记录至少两种方案比较、调用顺序/时序图、时限、故障表、接口 schema 和反例；纯实现细节可自行确定。涉及旧会话强制退出、撤权语义或维护窗口的变化，先向用户提供具体影响和决策选项。V3-02-B 未满足不得连接首个远程业务服务；V3-03-A 要再次核实迁移与实际组件版本。

验收关联：V3-01-04、V3-02-02/07、V3-03-02/03/04、V3-04-05/06、V3-INV-01/17。决策关闭时记录决策依据/授权，不把当前 OPEN 悄悄改 ACCEPTED。

## V3-01-C 补充（2026-12-26）

**方案比较（技术细节，Agent 在授权内确定）**

| 方案 | 结论 |
|---|---|
| A. facade 动作信封（HMAC、≤30 s、nonce）+ authority 每次复核 | 选定：不扩散 Session、无跨库身份查询、失联可关闭；与现状每请求/每事务重验一致 |
| B. document 持有浏览器 Session/CSRF 自查 | 拒绝：跨服务传播会话、拆库后仍直连身份表 |
| C. 立即上 OIDC/JWT | 本阶段不选：改变撤权/重登语义与部署范围，需用户批准，03 再核实组件 |

**冻结内容**：verify 请求/响应字段、服务签名串与有效期、nonce 防重放、动作清单、校验时点（上传/下载/领取/交接/确认/发布/案件动作）、`revocationEpoch`、失联与撤权竞态语义。技术协议不改现有角色政策与撤权即时性。

**02 可实现范围**：单体 authority 暴露最小 verify；document 只经信封取得 actor/space/action，不共享登录库账号；旧 Session/CSRF/Basic 兼容由 facade 保持。

**仍 OPEN（需用户决定才可变）**：撤权即时性承诺是否收紧、是否强制旧会话重登、OIDC/组件选型与密码迁移、维护窗口。02-B 未通过 verify/撤权反例前不得连接首个远程业务服务。

**验证映射**：V3-01-04 由本 ADR + 契约 + 本地反例（撤权后台不重建、跨租户证据 404）承担；02-B/03-A 用真实多进程补测响应丢失、重放、authority 失联。

## V3-03-A 补充（2026-12-26）：identity 组件、会话兼容与切换窗口

**状态不变**：本节只冻结 03 的技术实现与迁移窗口；撤权即时性、强制重登、OIDC/身份产品选型、维护窗口的产品含义仍 OPEN，需用户批准才可变。本阶段实现保持现有语义。

**组件与版本核实（实测，非推测）**

| 项 | 实测值/命令 | 结论 |
|---|---|---|
| 运行 JDK | `java -version` → 21.0.11 LTS | 沿用 Java 21，不升级 |
| Spring Boot | `mvnw -o -pl legacy-host dependency:list` → `spring-boot:4.1.3` | 沿用现锁定版本 |
| Spring Security | 同上 → `spring-security-core/config/web:7.1.3` | 表单登录、Basic、CSRF、`BCryptPasswordEncoder` 均为现有依赖，不新增组件 |
| 密码哈希 | `V10` 校验 `^\$2[aby]\$[0-9]{2}\$[./A-Za-z0-9]{53}$`；`SecurityConfiguration` 用 `BCryptPasswordEncoder` | 迁移原样复制，不重置、不换算法、不提强度 |
| 内部身份通道 | 02-B 已实现 HMAC 信封（`identity-action-verification` 1.0） | 03 迁 identity 后字段与签名串不变 |

**方案选择（技术细节，授权内决定）**

| 方案 | 结论 |
|---|---|
| A. identity 提供 verify + 目录/认证内部 API，浏览器 Session 仍由宿主（访问入口）持有 | 选定：Session/CSRF/Basic/Thymeleaf 原样保留；identity 不签发浏览器令牌；撤权在宿主每次校验点经 verify 生效 |
| B. 浏览器 Session 迁 identity（共享会话存储或统一会话） | 拒绝：需要新的会话存储/中间件，改变重登语义与部署范围，且 02 桥的“每次动作复核”退化为会话内缓存 |
| C. 立即 OIDC/JWT | 不选：改变撤权/重登语义，需用户批准；03 只核实组件，不更换 |

**认证委托**：宿主 `UserDetailsService` 不再读 `audit_login`，改为调用 identity `POST /internal/identity/authenticate`（identity 内完成 BCrypt 校验）。失败语义保持：账号不存在/停用/密码错误 → 认证失败；宿主不缓存密码或哈希。内部通道只在本机/受控网络，禁止记录请求体，密码不落库、不入日志、不进 Git。

**会话/Basic/CSRF 兼容边界**：保留 `/login` 表单登录、HTTP Basic、CSRF（仅 `/internal/**` 忽略）、切换企业后重签 CSRF 令牌、退出后跳转 `/login?logout`；Session 超时与 Cookie 名称不变。identity 不接触浏览器 Cookie。

**服务身份与用户身份**：内部调用方（`legacy-host`/`document`/`audit`/`dispute`/`gateway`）用服务信封自证；用户身份只能来自 identity 的 verify/authenticate 结果。伪造租户/角色头、过期/错误受众、无效签名、重放 nonce 均拒绝；identity 失联时宿主用户动作 503，后台暂停领取，不回退缓存。

**撤权顺序（与现状一致，不新增承诺）**：身份写操作（禁用、移出企业、改角色、切企业、会话失效）在 identity 本地事务提交后 `revocationEpoch` 单调 +1；宿主/业务服务在**下一次校验点**（每请求、每事务 `revalidate`、后台领取/交接、发布/确认）重新 verify 才放行。已进入数据库写事务的动作按现有“事务内重验”语义判定，不宣称事务级即时撤权。

**校验时点（03 沿用 01 冻结表）**：登录/切企业、每请求过滤器、每次租户事务、document 领取/交接、候选确认、合同发布、复算提交、案件动作、后台重建身份；任一失败即拒绝，不落业务事实。

**迁移窗口与单写切换**：隔离演练窗口步骤 = 只读复制 → 行数/哈希/角色/邀请对账 → 暂停旧身份写（宿主 seed、注册、组织/成员/邀请入口返回维护提示）→ 切换到 identity 单写 → 宿主与 document 改指 identity verify → 验证登录/注册/邀请/撤权 → 观察后关闭旧写路径。**会话处理**：宿主进程与 Session 存储不变，切换后首次请求即经 identity 复核；失败时按现有语义 403/重登，不强制全体改密、不批量踢出。窗口长度与是否在线迁移属于运维决策，本阶段只在隔离环境演练，不部署用户实例。

**回退**：切换后若 identity 已有新写入（注册/邀请/成员/角色），不得用旧备份覆盖；先停写、导出新事实与 epoch 水位，验证反向导入或前向修复后再恢复旧路径。旧 `app_user` 等表在回退窗口内只读保留，不再授予写权限。

**删除与退役计划**：03-D 停用宿主 seed、`audit_register_account` 写入口、组织/成员/邀请直写；`/internal/identity/verify` 由 identity 提供；宿主保留兼容代理（注册/组织页面仍可用）。V3-05 收口时再评估删除宿主身份表与函数，不在 03 删除历史迁移。

## V3-03-D 补充（2026-12-26）：单写收尾、授权回收与回退演练

**状态不变**：AUTH 产品语义（撤权即时性承诺、强制重登、OIDC、维护窗口）仍 OPEN；本批只把“身份唯一写者是 identity”落实到宿主运行路径。

| 决定 | 内容 | 后果 |
|---|---|---|
| 停宿主 seed | 删除 `SecurityConfiguration.seedUsers` 与 `ADMIN_PASSWORD`/`REVIEWER_PASSWORD`/`VIEWER_PASSWORD` 配置；账号只由 identity 创建（注册页或目录 API） | 宿主启动后 `app_user` 行数不变；演示/新环境首个账号走注册页 |
| 回收身份函数授权 | `RuntimeDatabaseProvisioner` 不再给运行账号授予 `audit_login`、`audit_identity_space`、`audit_register_account`、`audit_member_role`、`audit_initial_manager`、`audit_invitation_consumed`、`audit_account_invitable`、`audit_platform_admin` 的 EXECUTE | 任何回退到旧函数的代码路径直接 `permission denied`（失败关闭），不会静默双写；非身份函数（Batch/文档/复算/`claim_key`）授权不变 |
| 兼容代理保留 | 宿主 `/internal/identity/verify` 只做透明转发，不裁决、不回退本地校验 | document 已直连 identity；保留该端点仅为尚未改指的旧调用方。**退役条件**：全仓库无调用方（`DOCUMENT_AUTHORITY_URL` 直连 identity 且 02 桥客户端全部下线）后，在后续阶段删除该端点与宿主 `IdentityAuthority` |
| 身份表只读保留 | 宿主库 `app_user`/`organization`/`membership`/`invitation`/`identity_revocation_epoch` 与身份函数不删除（V1～V51 历史迁移只读） | 回退窗口内仍可写入反向副本供旧版本运行；生产运行账号已无写函数权限 |

**回退演练（隔离环境实测）**：把 identity 五表反向复制到宿主库副本，行数与逐行摘要完全一致；上一版本（`abbdd50`）在该副本上可认证**切换后新增**的账号（`c03_owner_*` 登录 302、工作台 200、企业空间 1 个），且切换后被移除的成员登录后可见空间数 0（撤权未被回退复活）。演练脚本 `work/v3-microservices/D/rollback.ps1`、`work/v3-microservices/D/base-login.ps1`，证据见 `docs/v3/evidence/V3-03-D-report.md`。
