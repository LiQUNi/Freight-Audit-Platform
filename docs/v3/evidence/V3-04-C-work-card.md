# V3-04-C 工作卡：audit 实际服务/DB/迁移与调用方切换

- 阶段/批次ID、状态：V3-04-C，IN_PROGRESS（2026-12-26）。
- 用户授权原文/范围、提交权限、阶段前置证据：用户原文“现在授权完整执行 V3-03，V3-04,V3-05阶段开发，全部完成后停止”。含 V3-04 全部批次与门禁后本地提交；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。前置 V3-04-A/B PASSED（[A 报告](V3-04-A-report.md)、[B 报告](V3-04-B-report.md)、[ADR-003 §V3-04-B](../decisions/ADR-003-financial-boundary.md)）。分支 `v3/microservices`，base `1b9d597`，开工 HEAD `471d181`，工作区干净（仅 Git 忽略的 `reports/`、`work/`）。
- 分支/base HEAD、已有staged/unstaged/untracked保护：开工无 staged/unstaged 用户改动；不 `git add .`，不 `git stash/reset/clean`，不覆盖用户文件。
- 业务问题、真实入口→调用者→事务/SQL/下游：见 [V3-04-A 报告](V3-04-A-report.md) §1/§3。audit 域 8 个 HTTP 入口族（`/api/tariffs/**`、`/api/relations/**`、`/api/relations/bills/**`、`/datasets/**` 与 `/runs/**`、`/api/queue|workspace`、`/api/tariffs/extract*`、调度/恢复、告警）约 6 000 行 Java、28 张业务表、25 个函数；当前全部写在过渡宿主同库，并与 `dispute_case`（队列/工作台/`requireCase`）、`source_document`/`tariff_candidate`（原件/候选）、`app_user`（身份）交叉。本批把正式合同/费率、数据集/输入、收费/调整/复核、评估/发现、账单复核与已发布结果迁到 audit 服务与独立库，宿主页面/REST 仅经签名信封调用 audit，不直连 audit 表。
- 本批输入/输出、状态/错误/超时/幂等语义：
  - 输入：宿主页面/REST 的既有请求（合同草稿/修订/送审/复核/发布/撤回/附件映射、CSV/JSON 数据集与关系导入、账单候选录入与确认、调整确认/驳回、重复复核、run 提交/恢复/取消、结果队列/导出/统计、合同提取任务转发）。
  - 输出：与现版本相同的 HTTP 形状（JSON 数组/对象、`text/csv` 导出、`application/octet-stream` 原件/附件流）与中文错误消息；新增 409 语义保持：`VERSION_CONFLICT`、`SOURCE_CONFLICT`、`INVALID_TRANSITION`。
  - 幂等/并发：`claimKey` 语义沿用 04-B；数据集按 `(space,kind,sha256)` 去重；同一 `input_revision` 至多一个未完成 run；500 票块 checkpoint 与发布原子性沿用 D 批前语义（本批不迁调度）。
  - 失联：audit 不可达时宿主统一 503 `AUDIT_UNAVAILABLE`，禁止回退写宿主库；`audit.remote.enabled=false` 为回退开关，只用于回退演练与旧测试基座。
- 数据owner、受影响契约版本与消费者：audit 拥有合同/费率/映射、数据集/输入/交运修订、账单/收费修订/调整/重复复核、期望收费/评估/发现、run/结果、告警/事件；dispute 拥有 `confirmed_difference`/`case_allocation`/案件（05）；document 拥有原件/候选。新增内部契约 `audit-core` 1.0（[契约](../contracts/audit-core.md)）。缺口处理：G1 `bill_review(_line)`、G2 `tariff_candidate_ref` 本地投影（ExtractionReady 幂等消费）、G3 宿主组合（audit 不读 dispute）、G4 去跨域 FK 改受控引用+本地摘要、G5 `candidate_usable`/`bill_line_guard` 改本地快照、G6 `audit_alert` 补 FORCE RLS、G7 本域 `audit_event`、G8 Spring Batch 元数据留 D。
- 允许文件（显式清单）、排除项：`services/audit-service/**`（V2/V3 迁移、`domain/`、`web/`、`security/`、测试、pom 依赖、`application.properties`）；`legacy-host/**` 仅限 audit 页面/REST 的远程 facade、`AuditRemoteClient`、配置开关与对应测试适配；根 `pom.xml` 仅在需要模块依赖时改；`docs/v3/**`（ledger、evidence、新契约、data-ownership/ADR 补充、handoff）。排除：identity/document/dispute 服务代码、宿主 V1～V51 历史迁移（只读）、用户 8086/8087 实例与其库、`local-runtime/pg-password.txt`、`work/` 凭据。
- 白名单外必要修复：预计无；若迁移过程发现触发器/索引在独立库不可建，按“失败断言→调用链→必要性→最小范围→补测”记录后修。
- 全局不变量、spec验收ID及实际测试/DB断言映射：
  - V3-04-01（独立构建/迁移/DB、正式事实与合同复核/统计归属）→ audit 模块 `clean verify`、独立 Flyway V2 空库迁移、`DatabaseRoleCheck` 非 owner、跨库访问反证（audit 库无 dispute/document/identity 表）。
  - V3-04-02（两条计价路径逐项金额/单位/币种/日期/原因/质量/资格相同）→ 迁移前后同源数据集对照（宿主旧实现 vs audit 新实现），金额/币种/日期/质量/资格逐字段相等。
  - V3-04-05（输入闭包与源事实 409、跨域引用受控、撤权与块提交时点）→ V35 守卫随 audit 重建、受控引用写入断言、撤权 403、块提交原子性。
  - V3-04-07（宿主 eligible/detail/create/submit 经契约可用；stable charge/obligation 不因新 run 重置）→ 04-B guard 复用 + 宿主案件资格经 audit 契约。
  - V3-04-08（跨域引用与反向守卫 DB 权限反证、删旧 FK 后不放行跨租户/未知版本）→ 直接 SELECT 他域表 0 行/权限拒绝、未知 candidate/原件引用被拒。
  - V3-INV-01/02/09/12/15/16 与 AUTH 撤权语义按 03 契约沿用。
- AUTH/FIN 等决策状态、待用户决定项：FIN 产品语义（重算减少后的更正、结案后新证据、LEGACY 多币种、维护窗口）仍 OPEN，本批不改；AUTH 不改；04-B 协议已冻结，本批复用不改造。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：audit 端口 8095；隔离容器 `audit-v3-04-c-pg`（标签 `audit.scope=r4-isolated`，库 `audit_v3_04_c`，运行账号 `audit_runtime` 非 owner，宿主旧库副本用于对照），结束即删除并记录；不触碰 8086/8087、`audit-v3-03-c-pg`(55443)；模型调用关闭（提取走 document，未配置密钥时拒绝）；密钥仅环境变量注入，不打印。
- 基线/失败反例及原始输入：
  1. audit 库出现 dispute/document/identity 表或宿主写 audit 表 → 失败。
  2. 队列/工作台页面在 audit 断开时仍返回案件状态（stale）→ 失败；必须 503 或无案件叠加的明确降级。
  3. 跨域 FK 删除后写入未知 `source_document_id`/`candidate_id` 被接受 → 失败。
  4. 同一数据集重复导入生成新 ID（幂等破坏）→ 失败。
  5. 调整/重复复核与 `ACTIVE/BOUND` guard 竞争写入成功 → 失败（复用 04-B 反例）。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：C1 迁移 V2（业务表/函数/触发器/RLS/G1～G8）+ audit 领域代码与 `/internal/audit/**` API；C2 宿主 Tariff/Parcel/Relations/Bill/Run 页面/REST 切远程 facade（`audit.remote.enabled`），未开启时保留旧实现；C3 document 引用与候选投影、ExtractionReady 消费者；C4 隔离复制/对账/单写切换；C5 队列/工作台反向读改宿主组合；C 门禁后逐文件提交；D/E 见 [plan](../phases/V3-04-audit/plan.md)。本批不停止宿主计算写者（E 批停用）。
- 退出条件、风险、阻塞与恢复动作：退出条件=audit 模块与全量 `clean verify` 全绿（含 Testcontainers）、V2 空库迁移与角色检查通过、C1～C5 断言证据齐备、跨库反证 0 违规、文档/台账更新完成。风险=领域代码复制后行为漂移 → 用同源数据集逐字段对照；远程切换导致页面回归 → 开关默认关闭至 C4 证据完成；上下文/时间不足 → 在批次内记录已做/未做，不把未完成标 PASSED。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：见 [V3-04-C 报告](V3-04-C-report.md)。C1（V2 模式/领域代码/内部 API）、C2（宿主远程 facade：合同/费率与附件归属、数据集/运行/结果、账单读、关系列表；`audit.remote.enabled`）、C3（document 事件幂等消费 + 候选投影 + 宿主转发）、C5（队列/工作台/详情页组合）已完成；C4 复制/对账演练已完成，证据 `reports/v3-microservices/V3-04/C4/20261227T045104Z/reconciliation.json`。D 批已实现（见 [D 报告](V3-04-D-report.md)）：audit 迁入 run/引擎/调度/outbox/恢复/关系确认/账单确认，宿主 facade 15 个远程入口；audit 测试 34/34（新增 `AuditRunAuthorityTest` 4），宿主相关 16/16；schema 对齐补齐 `tracking_normalized` 与 `audit_run.initiated_by`。全量 `clean verify` 287 测试、失败 0、跳过 8，tree `3614e62e…`，证据 `reports/v3-microservices/V3-04/D/20261227T051754Z/`；E 批门禁（默认切换/浏览器/多 worker/回退）未执行，C/D 均未提交。
- Git暂存文件清单、门禁、实际commit或未提交说明：门禁后逐文件 stage，本地提交，不 push。C/D 批未完成 E 前不提交。
- 下一动作/交接：C3 document 引用与 ExtractionReady 候选投影（`tariff_candidate_ref` 幂等消费），随后 C4/C5/D/E；宿主详情页/工作台在 C5 前不得默认开启 `audit.remote.enabled`。
