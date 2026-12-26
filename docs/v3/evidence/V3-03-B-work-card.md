# V3-03-B 工作卡：identity 服务与隔离身份复制

- 阶段/批次ID、状态：V3-03-B，PASSED（2026-12-26；未提交，随 V3-03 门禁）。
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“现在授权完整执行 V3-03，V3-04,V3-05阶段开发，全部完成后停止”；含 V3-03 A→B→C→D 与门禁后本地提交，不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。前置 V3-03-A PASSED（[工作卡](V3-03-A-work-card.md)、[报告](V3-03-A-report.md)）。
- 分支/base HEAD、已有staged/unstaged/untracked保护：分支 `v3/microservices`，base `abbdd50`；开工时工作区含 V3-03-A 的文档改动与 `services/identity-service/` 未跟踪文件，均属本阶段，不回退用户改动，不 `git add .`。
- 业务问题、真实入口→调用者→事务/SQL/下游：宿主登录/每请求重验/企业成员管理现直连 `app_user/membership/organization/invitation` 与 8 个 SECURITY DEFINER 函数；本批建立 identity 独立进程，提供 verify、authenticate、space/resolve 与目录内部 API，作为身份唯一可写权威；浏览器 Session/CSRF/Basic 仍留宿主（03-C 接）。
- 本批输入/输出、状态/错误/超时/幂等语义：输入为已签名服务信封（schema 1.0，HMAC-SHA256，≤30 s，±5 s，nonce）；输出为 `ALLOW` 决策或稳定 `reasonCode`。写操作要求 `payload.idempotencyKey`：同 key 同 `requestDigest` 返回同结果，不同摘要 409 `DUPLICATE_REQUEST`；重复用户名/邀请/成员返回既有语义而不覆盖。identity 失联由调用方按 503 关闭（本批不改变调用方）。
- 数据owner、受影响契约版本与消费者：identity 独占 `app_user/organization/membership/invitation/identity_revocation_epoch/audit_event/identity_idempotency`；密码哈希原样继承，不重置。契约 [identity-directory-and-session](../contracts/identity-directory-and-session.md) 1.0 与 [identity-action-verification](../contracts/identity-action-verification.md) 1.0；消费者为宿主（03-C）、document（改 authority URL）。
- 允许文件（显式清单）、排除项：`services/identity-service/**`（POM、独立 Flyway V1、Java、测试、配置）、根 `pom.xml` 仅新增 module（03-A 已加）、本阶段契约/工作卡/报告/台账/交接文档。排除：`legacy-host` 代码与迁移、`services/document-service`、V1～V51 历史迁移、用户运行实例、网关（03-C）。
- 白名单外必要修复：无（本批只新建模块）。
- 全局不变量、spec验收ID及实际测试/DB断言映射：撤销即时性/角色政策/个人空间 `user:<name>`/企业角色集合/密码 BCrypt/邀请 24 h 单次/平台 ADMIN 不获得客户业务权限均保持；`SWITCH_SPACE`/`revalidate` 语义不变。验收：V3-03-01（独立构建/迁移/库/运行账号、哈希与学生成/个人空间/企业/成员/邀请可核对）→ SchemaTest、MigrationCopyTest；V3-03-02（注册/登录/错误/成员/邀请/`ACCOUNT_DISABLED`）→ ApiTest；V3-03-04（签名/受众/过期/重放/失联不降级）→ AuthorityTest；V3-03-05（RLS/运行账号非 owner）→ SchemaTest。
- AUTH/FIN等决策状态、待用户决定项：AUTH 产品语义（撤权即时性承诺、强制重登、OIDC、维护窗口）保持 OPEN，本批不弱化也不加强；FIN 不涉及。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：只使用 Testcontainers 新建 `postgres:16-alpine` 容器，随机宿主端口、独立库名、测试结束删除；不触碰 8086/8087、`work/` 凭据、`local-runtime/pg-password.txt`；测试密钥仅为固定测试串，不写日志、不入库。
- 基线/失败反例及原始输入：重复注册不覆盖；错误密码/不存在账号均 `BAD_CREDENTIALS`；禁用账号 `ACCOUNT_DISABLED`；非 MANAGER 邀请/移除被拒；移除 MANAGER 被拒；邀请重复/过期/错账号 `VALIDATION_FAILED`；伪造签名/过期信封/错受众/动作白名单外被拒；`DOCUMENT_PROCESS` 仅 document、`DOCUMENT_EXTRACT` 仅 legacy-host。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：1) 可信信封与动作清单；2) 独立迁移 V1（含幂等表）；3) verify/authenticate/resolve/目录 API；4) 隔离复制旧身份并逐项对账（仅测试内工具，源库最小复刻 V1/V2/V3/V10/V50 身份子集）；5) 生成证据。本批不切换单写、不涉及在途任务；回退在 03-D 验证。
- 退出条件、风险、阻塞与恢复动作：`.\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"` exit 0，identity 测试 0 失败；运行证据归档 `reports/v3-microservices/V3-03/B/<UTC>/`；风险为 Docker 不可用（此前 C 批曾需 TCP relay）与 Boot 4/Jackson 2 混用（沿用 document-service 的显式 `jackson-databind` 版本）。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：`clean verify` BUILD SUCCESS，identity 14 测试 0 失败；隔离容器 `v3-03b-identity-pg` 启动检查 health UP、owner 被拒；证据 `reports/v3-microservices/V3-03/B/20261226T152447Z/`（`verify.log`、`owner-rejected.log`、`startup.log`、`startup-check.txt`）；容器与应用已停止。详见 [报告](V3-03-B-report.md)。
- Git暂存文件清单、门禁、实际commit或未提交说明：本批新增 `services/identity-service/**`（POM、V1、Java、测试、配置）、本工作卡/报告、契约补充；未 stage，03-D 门禁后逐文件提交。
- 下一动作/交接：完成代码与测试 → clean verify → B 报告与台账 → 03-C。
