# 工作卡 V3-03-A：AUTH 重核、身份组件兼容与切换窗口冻结

- 阶段/批次ID、状态：V3-03 / V3-03-A，IN_PROGRESS（2026-12-26 起）
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“现在授权完整执行 V3-03，V3-04,V3-05阶段开发，全部完成后停止”。V3-02 已 PASSED（本地提交 `abbdd50`）。授权含三阶段全部批次与门禁后的本地提交；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。V3-03 前置：AUTH 协议技术细节已在 V3-01-C 冻结（[identity-action-verification](../contracts/identity-action-verification.md)），产品语义（撤权即时性、强制重登、OIDC/组件、维护窗口）仍 OPEN，本阶段**不改变**这些语义。
- 分支/base HEAD、已有staged/unstaged/untracked保护：`v3/microservices`，base `abbdd50`；开工 `git status --short` 为空，无用户未提交改动；不 reset/clean/stash。
- 业务问题、真实入口→调用者→事务/SQL/下游：浏览器登录 `SecurityConfiguration.users`（`audit_login`）→ Session；每请求过滤器重读 `app_user`+`membership`；`TenantAccess/TenantTransactions/TenantDataSource` 每事务调 `audit_identity_space` 重验；`RegistrationApplicationService.register` 写 `app_user`；`OrganizationApplicationService` 写 `organization/membership/invitation`；`IdentityAuthority.verify` 供 document 远程复核；`WorkspaceRepository/AuditStore/CaseRepository/ContractRepository` 直接读 `app_user/membership/organization/audit_login`。拆出 identity 后这些直读必须改经 identity 契约，且不得保留第二个可写身份源。
- 本批输入/输出、状态/错误/超时/幂等语义：输入=现有身份源码/迁移（V1 app_user、V2 enabled/space、V3 organization/membership/invitation、V10 身份目录函数与 RLS、V50 epoch）、V3-01/02 契约与 AUTH ADR；输出=组件与兼容核实记录、会话/Basic 兼容边界、撤权顺序与校验时点、identity 目录/登录内部契约冻结、迁移窗口/切换/回退方案、工作卡与报告。本批只写设计与文档，不改代码。
- 数据owner、受影响契约版本与消费者：owner=identity（`app_user`、`organization`、`membership`、`invitation`、`identity_revocation_epoch`、本地 `audit_event`）。消费者=宿主浏览器入口、document（verify）、后续 audit/dispute、访问入口。契约 schema 1.0：identity-action-verification（不改字段）+ 本批新增 identity-directory-and-session。
- 允许文件（显式清单）、排除项：`docs/v3/**`（台账、工作卡、报告、ADR-002 补充、contracts 新文件与 README、migration §6.2、architecture 如涉及）。排除：任何 Java/POM/配置/迁移/脚本/测试改动、V1～V51 历史迁移、角色/撤权产品语义、V3-04/05 实施。
- 白名单外必要修复：无。
- 全局不变量、spec验收ID及实际测试/DB断言映射：本批承担 V3-03-01/02/03/04/07/08 的**设计冻结**部分（不标完整 PASS）；不变量 V3-INV-01/02/12/17/18。断言落点写入 ADR 与契约，实际测试在 B/C/D。
- AUTH/FIN等决策状态、待用户决定项：AUTH 产品语义仍 OPEN 且不改：撤权即时性承诺（保持“下一次校验点生效”）、是否强制旧会话重登（本阶段不强制，迁移保留 Cookie/会话并在切换窗口要求重登，见迁移方案）、OIDC/组件选型（本阶段不引入，沿用 Spring Security 表单/basic + 内部 HMAC 信封）、维护窗口（隔离演练，不部署用户实例）。若后续要求更强/更弱撤权语义，需用户批准，不在实现中默默修订。FIN 不涉及。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：本批不启动进程/容器；后续 B/C/D 只用本阶段新建 `audit-v3-03-*` 隔离容器/库/角色，不触碰 8086/8087/55435 与用户库；不读/打印凭据；模型关闭。
- 基线/失败反例及原始输入：现有撤权语义（每请求/每事务重验）、`TenantAccess.worker` 后台重建、02-B/C 的撤权与失联反例、`SecurityConfiguration` Basic 兼容、CSRF 令牌切换企业后重签（`HttpSessionCsrfTokenRepository.saveToken`）。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：本批只冻结方案：①组件与版本核实（Spring Boot 4.1.3 + 内置 Spring Security，无新增中间件）；②会话/Basic/CSRF 兼容边界；③服务身份与用户身份双重验证；④撤权顺序与校验时点表；⑤身份迁移窗口、单写切换与写后回退；⑥29 号交接给 B。
- 退出条件、风险、阻塞与恢复动作：退出=设计文档与契约冻结、链接/编号检查通过、无代码改动；风险=宿主多处直读身份表（列清单见报告），切换时点若遗漏会造成“双写/双读”不一致，C 批以调用点清单逐项核对；阻塞=无。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：见 [A 报告](V3-03-A-report.md)。
- Git暂存文件清单、门禁、实际commit或未提交说明：本批随 V3-03 阶段门禁统一逐文件 stage；本批未 stage、未提交。
- 下一动作/交接：A 通过后进入 V3-03-B（创建 identity 模块/迁移/独立库/登录会话与隔离身份复制）。
