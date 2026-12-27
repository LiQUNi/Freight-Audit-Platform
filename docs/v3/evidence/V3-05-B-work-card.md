# V3-05-B 工作卡：dispute 独立服务与资金事实归属

- 阶段/批次ID、状态：V3-05-B，IN_PROGRESS（实现批；A 已 PASSED 并提交 `ddc7e35`）。
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“现在授权完整执行 V3-03，V3-04,V3-05阶段开发，全部完成后停止”，并确认“完整完成 05”。授权含每批门禁后的**本地提交**；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型/真实退款。前置：V3-05-A 报告冻结的映射、快照与对账口径；FIN 技术协议（[claim-admission](../contracts/claim-admission.md)）1.0 冻结、产品语义仍 OPEN。
- 分支/base HEAD、保护：分支 `v3/microservices`，base HEAD `ddc7e35`，开工时工作区干净；不 stash/reset/clean。
- 业务问题、真实入口→调用者→事务/SQL/下游：关系案件（`/api/cases/**`）与 LEGACY 兼容（`/cases/**`、`/api/recovery/**`）的金额权威需迁入 dispute 服务；跨库只能经 audit 的只读快照与 FIN 准入，不再 JOIN `charge_line`/`shipment_result`。消费者：宿主控制器/页面、队列与工作台投影（C 批切换）。
- 本批输入/输出、状态/错误/超时/幂等语义：输入= A 报告 §3～§6、audit FIN 契约、旧 `CaseRepository`/`DisputeService`/`RecoveryRepository` 语义。输出=`services/dispute-service`（独立 Flyway V1～V3）、内部 HTTP 契约、audit 只读快照端点、identity 10 个新动作。语义：建立/送审/退回/批准/登记/回执/到账/冲正/结案/取消、幂等 attemptKey、绑定失败 PENDING_BIND、释放失败 RELEASE_PENDING、audit 不可达 503 不建案不送审。
- 数据 owner、受影响契约版本与消费者：owner=dispute（9 表 + `recovery_balance` 视图）；audit 保留源事实与 `source_claim_guard`；identity 保留动作/角色。契约：ClaimAdmission 1.0（复用）、DisputeInternal 1.0（新增，信封 `X-Dispute-*`）、只读快照 1.0（audit 内部）。
- 允许文件（显式清单）：`services/dispute-service/**`（新模块）、`services/audit-service/src/main/java/.../domain/ClaimGuardRepository.java` 与 `web/InternalClaimController.java`（仅新增只读快照/资格端点）、`services/identity-service/.../IdentityAuthority.java`（新增动作）、`pom.xml`（加模块）、`docs/v3/contracts/identity-action-verification.md`、`docs/v3/evidence/V3-05-B-*.md`、`docs/v3/ledger.md`。排除：`legacy-host/**`（C 批）、宿主页面/脚本、既有 V1～V51 迁移、部署文件。
- 白名单外必要修复：无。发现 audit 资格分页缺少 `chargeRevisionId` 时按“本批新增端点字段补齐”处理并记录（报告 §5）。
- 全局不变量、spec 验收 ID：V3-05-01（独立构建/DB/迁移、runtime 不跨库）、V3-05-02（金额占用/回执/冲正/结案同事务）、V3-05-03（准入/来源保护、失联不放大额度）、V3-05-04（幂等建案/绑定收敛）、V3-05-05（LEGACY 兼容与核销）、V3-05-06（角色/禁止自审）、V3-05-07（历史映射/快照）实现侧；断言见 [不变量](../invariants.md) V3-INV-08/09/10/16。
- AUTH/FIN 决策状态：不新增产品语义；LEGACY 金额冻结、`recovery_balance` 仅 DISPUTE_SENT、快照只增不改均按 A 报告 C1/C3/G1 执行；产品语义仍 OPEN。
- 隔离进程/端口/库/账号：测试用 Testcontainers（`postgres:16-alpine`）独立容器与独立数据库；schema 测试另建 `nosuperuser nobypassrls` 运行角色；不使用 8086/8087、不读 `local-runtime/pg-password.txt`。
- 基线/失败反例：旧 `submit` 依赖同库 `for update` 与 `source_claim_guard` 查询；拆库后改为本地 `claim_binding` + audit `query` 双检，失联即 503（报告 §3.3）。
- 实施步骤、迁移/单写切换/在途任务/回退：B 只建服务与内部契约，宿主仍走本地路径（无双写）；C 批切默认远程并保留 `dispute.remote.enabled=false` 回退；D 批做隔离复制/对账/停宿主写权限。
- 退出条件、风险、阻塞：退出=模块可构建、18 项测试通过（真实 PG + 真实信封 + HTTP stub 模拟 identity/audit 契约）、audit/identity 回归 53 项通过、报告与 ledger 更新、逐文件提交。风险=audit 只读端点与 dispute 快照字段漂移（用 snapshot_hash 与 D 批对账兜底）；绑定补偿窗口（显式状态机，不静默）。
- 实际执行记录、证据与提交：见 [V3-05-B 报告](V3-05-B-report.md)。
- 下一动作/交接：V3-05-C 宿主组合切换（报告 §7）。
