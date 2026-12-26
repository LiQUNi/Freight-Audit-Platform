# V3-03-D 报告：身份单写收尾、旧 seed/旁路退场与回退演练

日期：2026-12-26。分支 `v3/microservices`，base `abbdd50`（工作区含 03-A/B/C 未提交改动）。授权：用户原文“现在授权完整执行 V3-03，V3-04,V3-05阶段开发，全部完成后停止”，含三阶段全部批次与门禁后本地提交；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。本批改 `legacy-host` 安全配置/运行账号授权、`scripts/Start-V3Preview.ps1`（去掉已废的 seed 口令）与 V3 文档；未改 V1～V51 历史迁移、未改 identity/document 业务语义、未触碰 8086/8087 用户实例。

## 1. 交付

| 交付 | 路径 | 说明 |
|---|---|---|
| 停宿主 seed | `security/SecurityConfiguration`（删除 `seedUsers` 与 `passwordEncoder`）、`application.properties`（删除 `ADMIN/REVIEWER/VIEWER_PASSWORD`） | 宿主不再创建/改写任何账号；账号只由 identity 创建 |
| 回收身份函数授权 | `security/RuntimeDatabaseProvisioner` | 运行账号不再获 8 个身份函数 EXECUTE；非身份函数（`claim_key`/Batch/文档/复算）授权不变 |
| 兼容端点决定 | [ADR-002 §V3-03-D](../decisions/ADR-002-identity-transition.md) | `/internal/identity/verify` 保留为透明代理并写明退役条件（无调用方后删除），document 已直连 identity |
| 回退演练 | `work/v3-microservices/D/rollback.ps1`、`base-login.ps1` | identity 五表反向复制到宿主库副本 + 上一版本运行验证 |
| 证据脚本 | `work/v3-microservices/D/multiprocess.ps1`、`browser-org.mjs` | 在 03-C 基础上增加“运行账号身份函数泄漏=0”“宿主 seed 行=0”“旧函数 permission denied”三项断言 |

## 2. 关键实现决定

- **失败关闭而非静默降级**：回收 EXECUTE 后，任何回退到 `audit_login`/`audit_register_account` 等旧函数的代码路径会直接 `permission denied`，不会被误当成“身份服务不可用”而缓存放行。
- **不删除历史身份表与函数**：V1～V51 迁移只读；宿主库仍保留五表与函数供回退窗口写入反向副本，但运行账号已无写函数权限，生产路径无法双写。
- **兼容代理只转发**：宿主 `IdentityAuthority` 不做本地校验、不去读身份表；保留仅为尚未改指的旧调用方，退役条件写入 ADR。
- **演示/新环境账号来源**：首个账号经注册页创建（identity 唯一写者）。`scripts/Start-V3Preview.ps1` 不再注入 `ADMIN_PASSWORD`，避免运维误以为宿主仍会建号。
- **测试口径**：`ReconciliationRoleAndHealthTest` 由“web 角色执行 seed”改为“宿主不再 seed”，并新增运行账号身份函数授权断言；`ApplicationFlowTest`/`LiveDocumentFlowTest` 去掉已废的 seed 口令属性。

## 3. 实际执行与证据

证据根：`reports/v3-microservices/V3-03/D/<UTC>/`（Git 忽略）。

| 动作 | 命令/方式 | 结果 |
|---|---|---|
| 全量门禁 | `mvn -B clean verify "-Daudit.testcontainers=true"`（`DOCKER_HOST=tcp://127.0.0.1:2375` relay） | 见 §4 |
| 多进程矩阵 | `work/v3-microservices/D/multiprocess.ps1`：identity 8098 + 宿主 8116 + document 8097 + gateway 8099，隔离容器 `audit-v3-03-c-pg`（55443）、库 `audit_v3_03_c`/`identity_v3_03_c`/`document_v3_03_c`、运行账号 `c03_runtime` | 见 §5 |
| 浏览器 | `work/v3-microservices/D/browser-org.mjs`（经 gateway） | 见 §5 |
| 回退复制 | `work/v3-microservices/D/rollback.ps1`：identity → `audit_v3_03_d_rollback`（宿主库模板克隆）五表反向复制 | 见 §6 |
| 上一版本验证 | `work/v3-microservices/D/base-login.ps1`：`git archive abbdd50` 构建上一版本并连接回退副本 | 见 §6 |

## 4. 门禁结果

| 目标 | 结果 |
|---|---|
| `mvn -B clean verify "-Daudit.testcontainers=true"`（5 模块） | **BUILD SUCCESS**；测试 244 个方法，0 失败、0 错误、8 跳过（live/真实模型用例按环境跳过） |
| 分层 | legacy-host 192（0/0/8）、document-service 33、identity-service 14、gateway 5 |
| 本批新增/改动测试 | `ReconciliationRoleAndHealthTest`：web 角色断言由“执行 seed”改为“不 seed”（`app_user` 行数 0），并新增运行账号不可执行 8 个身份函数；`ApplicationFlowTest` 自建 mock 平台账号（`admin`/`reviewer`/`viewer`，`space='team'`）替代原 seed；`IdentityFunctionGrants`（仅测试）为自建运行角色补测试所需授权，生产授权已回收 |
| 证据 | `reports/v3-microservices/V3-03/D/20261226T203800Z/verify.log`；全部测试使用 Testcontainers 新建隔离 PostgreSQL/RabbitMQ，结束即删除 |
| 过程中失败与修复（同一源码树收敛） | 首轮 `17 失败/22 错误`：运行角色缺身份函数授权（`audit_login` 等）→ 测试作用域显式补授权；`ApplicationFlowTest` 依赖原 seed 的 `admin` 账号 → 测试自建。第二轮 `6 失败/2 错误`：mock 平台账号空间写成 `user:admin` 而旧 seed 是 `team` → 改为 `team`。第三轮 2 错误：另两个运行角色测试同样需补授权 → 补 `ReconciliationMigrationTest`、`ReconciliationDispatchSchemaTest`、`ReconciliationDispatchFailureTest`、`SharedModelQuotaIntegrationTest`。最终全绿 |

## 5. 多进程矩阵与浏览器（`matrix.json`、`browser/browser.json`）

矩阵 19 项全部符合预期：gateway 健康与三上游、`/document/actuator/health` 200、登录 200、建企业+切换、接受邀请、移除成员→403、角色降级→403、停用→403、重登 200、identity 停机业务/登录→503 且 gateway→200、恢复→200、Basic→200、`browserExit=0`；本批新增三项：

| 断言 | 期望 | 实测 |
|---|---|---|
| 运行账号可执行身份函数数 | 0 | 0 |
| 宿主启动后 `app_user` 行数（先清历史 seed 行） | 0（不再 seed） | 0 |
| 运行账号执行 `audit_login('x')` | permission denied | `ERROR: permission denied for function audit_login` |

浏览器 9 项全过（邀请/错投/邀请复用/CSRF 轮换/角色边界/同企业可见数据集/他企业不可见/未授权切换 403/移除后 403），`errors=[]`。

## 6. 回退演练（V3-03-08）

**反向复制（`rollback.json`）**：宿主库模板克隆 `audit_v3_03_d_rollback` 后，从 identity 反向复制五表，逐表行数与逐行 `md5(string_agg(...))` 摘要一致。

| 表 | identity 行数 | 回退副本行数 | 摘要一致 |
|---|---|---|---|
| `app_user` | 6 | 6 | 是 |
| `organization` | 3 | 3 | 是 |
| `membership` | 3 | 3 | 是 |
| `invitation` | 2 | 2 | 是 |
| `identity_revocation_epoch` | 5 | 5 | 是 |

切换后新增账号 `check_c_c05adcba` 及其成员关系（`org:eb0f7783…`）在回退副本中存在（`newAccountPresentInRollback=true`、`newMembershipPresentInRollback=true`）。

**上一版本运行（`base-login.json`）**：`abbdd50` 构建的宿主任宿运行在回退副本上（owner 连接、`FLYWAY_ENABLED=false`、`SCHEDULE_ENABLED=false`）：

| 场景 | 结果 |
|---|---|
| 切换后新增账号 `c03_owner_*` 登录（密码 `C03-passw0rd`） | 302 → 工作台 200，`space=user:c03_owner_*`，可见企业空间 1 个 |
| 切换后被移除的成员 `c03_member_*` 登录 | 302 → 工作台 200，可见企业空间 **0** 个（撤权未被回退复活） |

结论：回退窗口内“新增身份事实不丢失、撤权不复活、历史业务引用仍可追溯”在隔离环境成立；生产回退仍按 ADR-002「先停写、导出新事实与 epoch 水位、验证反向导入或前向修复」执行，不用旧备份覆盖。

## 7. 未执行与保持 OPEN

- 未 push/merge/tag/release/部署用户实例/真实外发/付费调用；未触碰用户 8086/8087、`local-runtime/pg-password.txt`。
- AUTH 产品语义保持 OPEN（撤权即时性承诺、强制重登、OIDC、维护窗口）；本阶段为“下一校验点生效”。
- 未删除宿主历史身份表/functions 与 `/internal/identity/verify`（退役条件已写入 ADR-002，需后续阶段在确认无调用方后执行）。
- 未在用户实例执行任何身份切换或数据迁移。

## 8. 下一动作

按 AGENTS §6 逐文件 stage 03-A～D 改动并本地提交（不 push），随后进入 V3-04-A。
