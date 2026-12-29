# MyBatis 迁移执行台账

本台账是 P0–P6 的实际执行状态，既有 V3 台账不被替换。2026-12-29 用户授权「完整授权mybatis-migration00阶段与01,02阶段开发」：连续执行 P0、P1、P2。base main 96f9e712549281a960b35e5a1d3af5ff040568db；实施分支 `v3/mybatis-migration`（自 main 新建）；开工已存在上次六份审计及 V3 ledger/handoff 未提交修改、33 份方案 Markdown，全部保留。

| 阶段 | 范围 | 前置 | 状态 | 实测证据/提交 |
|---|---|---|---|---|
| P0 | 基线与范围 | 用户明确授权 | PASSED（性能 P01–P06 未验，已按 2026-12-29 用户决定 **ACCEPTED**，见[未验项收口](#未验项收口2026-12-29-用户决定按现状-accepted)） | [P0-A/B/C 工作卡](work-cards/P0-A.md)；`reports/v3-microservices/mybatis-migration/P0-{A,C}/20261228T162743Z/` / 未提交 |
| P1 | 事务/RLS | P0 PASSED | PASSED（P01–P06 未验、T05 复核未执行，均 **ACCEPTED**，见未验项收口） | P1-A/B/C 工作卡；`reports/.../P1-{A,C}/20261229*/`；本地提交 `2c5d92d` |
| P2 | 普通查询/身份/文档 | P1 PASSED | PASSED（出口根 verify BUILD SUCCESS，20261229T023500Z） | 见小批次 / 无 |
| P3 | 收费事实/合同 | P2 PASSED | PASSED（P3-A/B/C 全部通过，出口根 verify BUILD SUCCESS，20261229T033500Z；性能全量口径 **ACCEPTED**） | 见小批次 / P3-C `06fc417` |
| P4 | 复算/调度 | P3 PASSED | PASSED（出口根 verify BUILD SUCCESS，20261229T165000Z；MQ 运行期/回退演练/500 票压测 **ACCEPTED**） | 见小批次 / P4-E `0351282` |
| P5 | 资金与准入 | P4 PASSED | PASSED（出口根 verify BUILD SUCCESS，20261229T210500Z；跨服务同栈端到端等未验项 **ACCEPTED**，浏览器项已由 P6-F 闭合） | 见小批次 / P5-D `32b81fb` |
| P6 | 兼容/最终交付 | P5 PASSED | **PASSED（P6-A～P6-F 全部完成）**；2026-12-29 用户授权「授权 P6 阶段开发」「隔离实例浏览器复验」；P6-04 浏览器项由 P6-F 闭合，其余运行期/性能未验项按 2026-12-29 用户决定 **ACCEPTED** 收口 | 完成 / P6-A `b8bdc7c`、P6-B `63bf616`、P6-C `c558ce5`、P6-D `cdc857d`、P6-E `c36ea19`、P6-F `27181e2` |

## 小批次实际状态

| 批次 | 状态 | 实际工作卡/证据 | 验收/提交 |
|---|---|---|---|
| P0-A | PASSED | [工作卡](work-cards/P0-A.md)；923/923 静态对应、0 缺口、清单外 0 位置 | P0-01 / 未提交 |
| P0-B | PASSED | [工作卡](work-cards/P0-B.md)；[决策冻结](decisions.md) | P0-02 / 未提交 |
| P0-C | PASSED | [工作卡](work-cards/P0-C.md)；`mvn clean verify` exit 0，323 测试 0 失败 8 跳过 | P0-03、P0-04 / 未提交 |
| P1-A | PASSED | [工作卡](work-cards/P1-A.md)；四服务 16 用例同连接/回滚/REQUIRES_NEW；`reports/.../P1-A/20261229T005500Z/` | P1-01 / 已随 `2c5d92d` 提交 |
| P1-B | PASSED | [工作卡](work-cards/P1-B.md)；10 条 set_config 迁 `TenantContextMapper`，audit 4 + legacy 1 用例 | P1-01、02、04 / 已随 `2c5d92d` 提交 |
| P1-C | PASSED | [工作卡](work-cards/P1-C.md)；T08 5 用例；完整回归 349 运行 0 失败 8 跳过 | P1-03 / 已随 `2c5d92d` 提交 |
| P2-A | PASSED | [工作卡](work-cards/P2-A.md)；audit 读 + dispute 案件读迁 MyBatis；audit 57 / dispute 34 运行 0 失败（各 1 性能跳过）；P2-04 性能 6+3 路径达标；`reports/.../P2-A/20261229T013200Z/` | P2-01、P2-04 / 已提交 `56fe2df` |
| P2-B | PASSED | [工作卡](work-cards/P2-B.md)；identity 三 Mapper 迁移（非 owner 运行账号 oracle 等价/RLS/回滚/幂等）；identity 23 运行 0 失败，legacy 8 + gateway 6 通过；`reports/.../P2-B/20261229T020500Z/` | P2-02 / 已提交 `567f5f3` |
| P2-C | PASSED | [工作卡](work-cards/P2-C.md)；document 四组 Mapper/XML + 流式 bytea；document 41 运行 0 失败 1 跳过（性能守卫）；P2-03/P2-04 流式与批量性能达标；`reports/.../P2-C/20261229T021800Z/` | P2-03、P2-04 / 已提交 `bf42610` |
| P2-D | PASSED | [工作卡](work-cards/P2-D.md)；document 发布器/队列/信封 nonce 三组 Mapper；document 42 运行 0 失败 1 跳过；交付失败重试/幂等/队列/RLS 通过；`reports/.../P2-D/20261229T023000Z/` | P2-02、P2-03 / 已提交 `85af30b` |
| P3-A | PASSED | [工作卡](work-cards/P3-A.md)；五组 Mapper/XML 迁移合同/附件/收件箱/账单候选/关系查询；audit 62 运行 0 失败 1 跳过；等价/锁/CAS/RLS/错误语义通过；`reports/.../P3-A/20261229T025500Z/` | P3-01、P3-02 / 已提交 `6ed10f2` |
| P3-B | PASSED | [工作卡](work-cards/P3-B.md)；SourceFactMapper/ImportMapper 迁移导入/源事实/调整写；audit 64 运行 0 失败 1 跳过；等价/幂等/修订/状态 CAS/RLS 通过；`reports/.../P3-B/20261229T030200Z/` | P3-01、P3-03 / 已提交 `360dec2` |
| P3-C | PASSED | [工作卡](work-cards/P3-C.md)；集合 SQL/TypeHandler/500 行分块 + P3-04 对账；audit 66 运行 0 失败 2 跳过（性能守卫）；批量/读性能 P01/P02/P06 达标；`reports/.../P3-C/20261229T032500Z/` | P3-03、P3-04 / 已提交 `06fc417` |
| P4-A | PASSED | [工作卡](work-cards/P4-A.md)；RunMapper/DispatchMapper 18 语句迁移 run 生命周期/闭包/调度提交；新用例 4 + 受影响回归 20 运行 0 失败；`reports/.../P4-A/20261229T133000Z/` | P4-01 / 待提交 |
| P4-B | PASSED | [工作卡](work-cards/P4-B.md)；claim RETURNING/lockRun/dispatch claim/outbox claimDispatch；新用例 3 + 定向回归 10 运行 0 失败；`reports/.../P4-B/20261229T134500Z/` | P4-02 / 待提交 |
| P4-C | PASSED | [工作卡](work-cards/P4-C.md)；结果/明细读模型 12 + 写入 8 + event 1 + commitChunk；新用例 3 + audit 全量 76 运行 0 失败 2 跳过；`reports/.../P4-C/20261229T141000Z/` | P4-03 / 待提交 |
| P4-D | PASSED | [工作卡](work-cards/P4-D.md)；终态/取消/恢复 13 语句 + AuditBatch 12 语句 + restart 入口；新用例 4 + audit 全量 80 运行 0 失败 2 跳过；`reports/.../P4-D/20261229T144500Z/` | P4-04、P4-05 / 待提交 |
| P4-E | PASSED | [工作卡](work-cards/P4-E.md)；Outbox 7 + dispatch finish 9 + AlertWrite 7 语句；新用例 4 + audit 全量 84 运行 0 失败 2 跳过；`reports/.../P4-E/20261229T152000Z/` | P4-06 / 已提交 `0351282` |
| P4-F | PASSED | [工作卡](work-cards/P4-F.md)；根 reactor `clean verify -Daudit.testcontainers=true` BUILD SUCCESS，397 运行 0 失败 12 跳过；`reports/.../P4-F/20261229T165000Z/` | P4-01～06 回归 / 已提交 `a6a4385` |
| P5-A | PASSED | [工作卡](work-cards/P5-A.md)；ClaimGuardMapper 18 + SourceMutationMapper 9 语句迁移准入/源变更；新用例 5 + audit 全量 89 运行 0 失败 2 跳过（含 ClaimAdmissionTest 16/16）；`reports/.../P5-A/20261229T175500Z/` | P5-01 / 已提交 `3f0da28` |
| P5-B | PASSED | [工作卡](work-cards/P5-B.md)；CaseWrite 6 + ClaimBinding 11 + EventWrite 1 语句迁移建案/绑定/补偿/重试；新用例 5 + dispute 全量 39 运行 0 失败 1 跳过；`reports/.../P5-B/20261229T183500Z/` | P5-01、P5-04 / 已提交 `a7da62c` |
| P5-C | PASSED | [工作卡](work-cards/P5-C.md)；CaseWrite 增 16 + LegacyCase 7 语句迁移状态机/LEGACY 草稿与登记；新用例 5 + dispute 全量 44 运行 0 失败 1 跳过；`reports/.../P5-C/20261229T193000Z/` | P5-02 / 已提交 `6dd6f56` |
| P5-D | PASSED | [工作卡](work-cards/P5-D.md)；CaseWrite 再增 19 + RecoveryMapper 11 语句迁移回执/到账/冲正/结案/差额额度/批量导入；新用例 4 + dispute 全量 48 运行 0 失败 1 跳过；`reports/.../P5-D/20261229T201500Z/` | P5-03 / 已提交 `32b81fb` |
| P5-E | PASSED（含未验项） | [工作卡](work-cards/P5-E.md)；根 reactor `clean verify -Daudit.testcontainers=true` BUILD SUCCESS，416 运行 0 失败 12 跳过；`reports/.../P5-E/20261229T210500Z/` | P5-01～04 / 已提交 `0422b0d` |
| P6-A | PASSED | [工作卡](work-cards/P6-A.md)；8 组 Mapper/XML（137 语句，全局唯一短名）迁移 legacy 合同/文档任务/费率附件/账单候选/单据/提取/收件箱；legacy-host 全量 211 运行 0 失败 8 跳过（含新增 `LegacyCompatMigrationTest` 4/4）；`reports/.../P6-A/20261229T085252Z/` | P6-01、P6-03 / 已提交 `b8bdc7c` |
| P6-B | PASSED | [工作卡](work-cards/P6-B.md)；7 组 Mapper/XML（新增 200 语句，legacy-host 总 337 唯一）迁移 legacy 读模型/批次/队列/工作台/复算/调度/outbox/告警；移除 `AuditStore.jdbc()`；legacy-host 全量 213 运行 0 失败 8 跳过（新增 `LegacyReadModelMigrationTest` 2/2）；`reports/.../P6-B/20261229T092743Z/` | P6-01、P6-03 / 已提交 `63bf616` |
| P6-C | PASSED | [工作卡](work-cards/P6-C.md)；4 组 Mapper/XML（新增 65 语句，legacy-host 总 402 唯一）迁移 legacy 案件写路径/兼容回款/legacy 函件回退/配额日 epoch；legacy-host 全量 216 运行 0 失败 8 跳过（新增 `LegacyCaseRecoveryQuotaMigrationTest` 3/3）；`reports/.../P6-C/20261229T100737Z/` | P6-01、P6-02 / 待提交（SHA 下次补录） |
| P6-D | PASSED | [工作卡](work-cards/P6-D.md)；迁移 audit-service 最后 2 条业务 JDBC（`AuditEventMapper.recovery`、`DispatchMapper.supersede`），移除 3 个类 JDBC 依赖与 2 个未使用 import，README 持久层说明更新；全仓业务类 JDBC 命中 0、仅余批准白名单；audit-service 89 运行 0 失败 2 跳过、legacy-host 216 运行 0 失败 8 跳过；`reports/.../P6-D/20261229T101949Z/` | P6-03 / 已提交 `cdc857d` |
| P6-E | PASSED（含 1 项如实登记未验） | [工作卡](work-cards/P6-E.md)；根 reactor `clean verify` 7/7 SUCCESS，合计 425 运行 0 失败 12 跳过，legacy-host 207→216（+9 新增定向测试）零回归；零残留复扫仅余批准白名单；`reports/.../P6-E/20261229T103208Z/`；**未验**：P6-04 真实普通账号浏览器复验（需启动隔离实例，未授权本批执行，P6 未改 HTTP 契约/页面）；该缺口已由 P6-F 闭合 | P6-04（除浏览器复验）、P6-05 / 已提交 `c36ea19` |
| P6-F | PASSED（2026-12-29 用户授权「隔离实例浏览器复验」） | [工作卡](work-cards/P6-F.md)；新建隔离 project `freight-audit-v3-p6f`（网关 127.0.0.1:18099，仅本批命名卷）；`Verify-V3Compose.ps1` 9/9 通过；真实 Chromium 普通账号全链 **11/11 通过、0 页面错误、13 张 1366/390 截图、横向溢出 0px**；双企业多租户隔离与费率附件原件保护、只读角色、LEGACY 旧数据集与关系路径全链断言通过；`pg_stat_user_tables` 证明五库真实落库；停容器未删卷；`reports/.../P6-F/20261229T105931Z/`；base HEAD `a0dd0b1` | P6-04 浏览器项 / 已提交 `27181e2` |

## 未验项收口（2026-12-29 用户决定：按现状 ACCEPTED）

用户 2026-12-29 指示「按现状收口，在台账标注 ACCEPTED」。下列条目**仍为未验（ACCEPTED），不等于已验证、不转写为 PASS**；阶段 PASS 依据是已完成的同源离线回归与 P6-F 隔离实例浏览器复验。任一条目如后续获授权补测，按对应验收 ID 重新登记结果。

| # | 未验项（登记来源） | 事实 | 风险/影响（收口后仍存在） |
|---|---|---|---|
| A1 | 性能 P01–P06 全量口径（P0-C、P1-C、P3-C） | P0/P1 为 NOT_RUN；后续仅小样本实测：500 行批量、100 行调整批量、2000 样本读；P03/P06 的 500/5 千/5 万/10 万票规模、并发 2/4/8、WAL/GC 明细与 explain plan 未采集 | 不对“迁移后大规模吞吐与资源占用不劣化”作承诺；容量结论沿用 V3-06-C 报告（单体/四服务口径），非本次迁移后同源数据 |
| A2 | 真实 RabbitMQ 投递/确认与 Spring Batch 孤儿恢复运行期（P4-F、P5-E） | 自动化仅在 Testcontainers 内断言 outbox/claim/finish 语句与状态机；P6-F 隔离实例中 `AUDIT_PUBLISHER_ENABLED=false`、consumer 关闭，未走真实 broker 投递/重投/ACK 窗口 | 消息可靠性与“重投不构成重复执行”的运行期证据缺失；异常恢复仅由 SQL 级与既有 04 矩阵证据支撑 |
| A3 | 隔离升级/回退演练（P4-F、P5-E、各阶段） | 以“无 schema/迁移变更，回退=回到前一同源已测 commit”论证，未做同源 artifact 换版实机演练 | 真机换版/回退步骤未演练；回退仍以代码级回退为前提，无数据回退动作要求 |
| A4 | 真实 500 票吞吐与并发压测（P3-C、P4-F、P5-E） | 性能守卫测试默认 profile 跳过，未跑 500 票 chunk 实际吞吐与多并发 | 分块/checkpoint 原子提交的正确性有测试覆盖，但吞吐与并发争用表现未测 |
| A5 | T05“嵌套 scope 换租户必须拒绝”（P1-B、P1-C） | 未新增拦截实现；现有调用链不存在嵌套换租户路径，新增拦截属行为变更，P6 各批未复核 | 若未来引入嵌套换租户调用，当前无运行期拒绝证据；需在新调用出现时补实现与断言 |
| A6 | 真实 audit→dispute→legacy-host 同栈端到端（P5-E） | P6-F 运行中 `AUDIT_REMOTE_ENABLED=true`、`DISPUTE_REMOTE_ENABLED=true`，经网关实际走过导入→复算→建案→送审→登记→回执→到账→冲正→结案，audit 库 `shipment_result 16`、`dispute_case`/`refund_entry` 等独立落库（见 P6-F 证据） | 可作运行期佐证，但未按 P5-E 未验项正式登记为闭合；不得据此宣称故障/并发场景下的跨服务一致性已验证 |

不属于上表、仍保持未授权的动作：push/merge/tag/release、部署真实用户实例、真实外发与付费模型调用。上述 ACCEPTED 仅表示“按现状收口”，不构成对 A1–A6 的技术批准或对外承诺。

## 当前停止点

- P0 已完成：923 条静态对应性复核（0 缺口）、决策 D-MB-01～05 冻结、完整离线回归 323 测试 0 失败（8 跳过）、规则吞吐基线；P01–P06 DB 级指标 NOT_RUN，协议见 decisions D-MB-03，在 P2 各批补验。
- P2 全部完成（PASSED）：P2-A `56fe2df`、P2-B `567f5f3`、P2-C `bf42610`、P2-D `85af30b`；根 reactor `clean verify -Daudit.testcontainers=true` BUILD SUCCESS（legacy-host 207/8 跳过、document 43/1 跳过、identity 23/0、audit 57/1 跳过、dispute 34/1 跳过、gateway 6/0）；证据 `reports/.../P2-exit/20261229T023500Z/`。
- P3 全部完成（PASSED）：P3-A `6ed10f2`、P3-B `360dec2`、P3-C 待提交（SHA 于下一次正常文档提交补录）；根 reactor `clean verify -Daudit.testcontainers=true` BUILD SUCCESS，总耗时 11:44（legacy-host 207/8 跳过、document 43/1 跳过、identity 23/0、audit 66/2 跳过、dispute 34/1 跳过、gateway 6/0，合计 379 运行 0 失败 12 跳过）；证据 `reports/.../P3-exit/20261229T033500Z/`；P3-03/P3-04 对账与 P01/P02/P06 性能证据见 `reports/.../P3-C/20261229T032500Z/`。
- 环境结论：Testcontainers 必须在沙箱外运行（沙箱内无法连接 Docker，是环境限制非代码失败）；实际解析 Testcontainers 2.0.5 / mybatis 3.5.19 / mybatis-spring 4.1.0。
- 未 push；未操作既有 `audit-v3-03-c-pg`、用户 8086/8087 或在用库；无模型调用与真实外发。
- P3-C 提交 SHA 补录：`06fc417`（feat(audit): migrate source fact batch operations to MyBatis (P3-C)）。
- 2026-12-29 用户授权「完整授权04，05阶段开发，04开发完成后自动进入05阶段开发，05阶段开发完成后停止」；base HEAD `06fc417`，分支 `v3/mybatis-migration`。
- P4-A PASSED（本批）：RunMapper 12 + DispatchMapper 6 语句迁移 run 生命周期/输入闭包/调度提交；`AuditRunLifecycleMigrationTest` 4/4 + 受影响回归 20 运行 0 失败；证据 `reports/.../P4-A/20261229T133000Z/`，本地提交 `cc3cc81`。
- P4-B PASSED：claim RETURNING/lockRun/dispatch claim/outbox claimDispatch；`AuditRunLeaseMigrationTest` 3/3 + 定向回归 10 运行 0 失败；证据 `reports/.../P4-B/20261229T134500Z/`，本地提交 `d22f8e7`。
- P4-C PASSED：RatingReadMapper/AuditResultMapper/AuditEventMapper + commitChunk；新用例 3/3 + audit 全量 76 运行 0 失败 2 跳过；证据 `reports/.../P4-C/20261229T141000Z/`，本地提交 `dc1444a`。
- P4-D PASSED：终态/取消/恢复 13 + AuditBatch 12 语句 + restart 入口；新用例 4/4 + audit 全量 80 运行 0 失败 2 跳过；证据 `reports/.../P4-D/20261229T144500Z/`，本地提交 `2f1164c`。
- P4-E PASSED：Outbox 7 + dispatch finish 9 + AlertWrite 7 语句；新用例 4/4 + audit 全量 84 运行 0 失败 2 跳过；证据 `reports/.../P4-E/20261229T152000Z/`，本地提交 `0351282`。
- P4 全部完成（PASSED）：P4-A `cc3cc81`、P4-B `d22f8e7`、P4-C `dc1444a`、P4-D `2f1164c`、P4-E `0351282`；P4-F 出口根 reactor `clean verify -Daudit.testcontainers=true` BUILD SUCCESS，总耗时 12:50（legacy-host 207/8 跳过、document 43/1 跳过、identity 23/0、audit 84/2 跳过、dispute 34/1 跳过、gateway 6/0，合计 397 运行 0 失败 12 跳过）；证据 `reports/.../P4-F/20261229T165000Z/`。未验项：真实 RabbitMQ 投递/确认、Spring Batch 孤儿恢复运行期、普通账号浏览器链路、隔离升级/回退、真实 500 票吞吐。
- 环境说明：本机 Docker Desktop 引擎会随启动它的父 shell 退出被回收，也会在无容器时进入空闲停机；根 reactor 与 `docker desktop start` 必须放在同一 shell 生存期内（另保留 keepalive 容器）。legacy-host 用 `-Daudit.testcontainers=true` 走容器，不依赖 `127.0.0.1:55435` 本地实例；未操作任何用户容器/库。
- P5-A PASSED：`ClaimGuardMapper` 18 + `SourceMutationMapper` 9 语句迁移准入查询/绑定释放与补收冲销调整（行锁、0 行、`returning`、事件同事务保持）；新用例 `ClaimGuardMigrationTest` 5/5 + audit 全量 89 运行 0 失败 2 跳过（`ClaimAdmissionTest` 16/16）；证据 `reports/.../P5-A/20261229T175500Z/`，本地提交 `3f0da28`。
- P5-B PASSED：`CaseWriteMapper` 6 + `ClaimBindingMapper` 11 + `EventWriteMapper` 1 语句迁移建案/占用/绑定/补偿取消/后台重试（4xx 补偿与 5xx 留待重试语义保持）；新用例 `CaseBindingMigrationTest` 5/5 + dispute 全量 39 运行 0 失败 1 跳过；证据 `reports/.../P5-B/20261229T183500Z/`，本地提交 `a7da62c`。
- P5-C PASSED：`CaseWriteMapper` 再增 16 + `LegacyCaseMapper` 7 语句迁移审批/退回/登记/取消/关闭与 LEGACY 草稿/指纹；本地行锁、版本 CAS、状态谓词与事件同事务保持；新用例 `CaseStateMachineMigrationTest` 5/5 + dispute 全量 44 运行 0 失败 1 跳过；证据 `reports/.../P5-C/20261229T193000Z/`，本地提交 `6dd6f56`。
- P5-D PASSED：`CaseWriteMapper` 再增 19 + `RecoveryMapper` 11 语句迁移回执/到账/冲正/结案/差额确认与额度/LEGACY 余额与批量导入（净额一致、唯一约束、整批原子性保持；`CaseRepository` 已无 JDBC 语句）；新用例 `CaseSettlementMigrationTest` 4/4 + dispute 全量 48 运行 0 失败 1 跳过；证据 `reports/.../P5-D/20261229T201500Z/`，本地提交 `32b81fb`。
- P5-E PASSED（含未验项）：根 reactor `clean verify -Daudit.testcontainers=true` BUILD SUCCESS，12:40 min，合计 **416 运行 0 失败 0 错误 12 跳过**（legacy-host 207/8、document 43/1、identity 23/0、audit 89/2、dispute 48/1、gateway 6/0）；证据 `reports/.../P5-E/20261229T210500Z/`。
- P5 全部完成（PASSED）：P5-A `3f0da28`、P5-B `a7da62c`、P5-C `6dd6f56`、P5-D `32b81fb`、P5-E 出口根 verify。未验项：真实 audit→dispute 双服务同栈端到端、真实 RabbitMQ 投递/确认与 Spring Batch 孤儿恢复、普通账号浏览器链路、隔离升级/回退演练、真实 500 票吞吐与并发压测（性能守卫默认跳过）。（浏览器链路已由 P6-F 闭合；其余见未验项收口 A1–A4、A6，2026-12-29 ACCEPTED。）
- P5 停止点：用户授权「完整授权04，05阶段开发…05阶段开发完成后停止」已执行完毕，2026-12-29 曾按授权停止，不进入 P6；随后收到新授权。
- 2026-12-29 用户授权「授权 P6 阶段开发」；base HEAD `0422b0d`，分支 `v3/mybatis-migration`；范围 P6-A～P6-E，不 push/合并/tag/release/部署真实实例。
- P6-A PASSED：`DocumentInboxMapper` 5 + `ContractWriteMapper` 30 + `CandidateEvidenceMapper` 4 + `DocumentTaskMapper` 29 + `RateAttachmentMapper` 29 + `SourceDocumentMapper` 5 + `ExtractionMapper` 6 + `BillCandidateMapper` 18（共 126 新语句；legacy-host Mapper 总 137）迁移 legacy 合同状态机/候选页块 bytea/文档任务租约与队列函数/费率附件批量行与映射门槛/账单候选/单据/提取/收件箱；10 个业务类零 JDBC 残留；新用例 `LegacyCompatMigrationTest` 4/4 + legacy-host 全量 211 运行 0 失败 8 跳过（含 `CaseReadModelParityTest` 通过，Mapper 短名全局唯一无 Ambiguity）；证据 `reports/.../P6-A/20261229T085252Z/`；下一步 P6-B。
- P6-F PASSED（2026-12-29 用户授权「隔离实例浏览器复验」）：新建隔离 project `freight-audit-v3-p6f`（`-p` 覆盖顶层 name，仅本批命名卷 `freight-audit-v3-p6f_v3-*`；仅 gateway 发布 127.0.0.1:18099，未占用 8086/8087，既有 `freight-audit-v3` 容器停用状态未被触碰）；`up -d --build` EXIT=0、`Verify-V3Compose.ps1` **9/9 通过**；真实 Chromium 普通账号全链（`scripts/v3/e2e-delivery.mjs`）**ok=true、11/11 检查、页面错误 0、13 张 1366/390 截图、15 组视口横向溢出 0px**；多租户（跨租户 404 / 检索 0 / 队列 404）与费率附件原件保护（owner 200 / 跨租户 404）、只读角色、关系路径与 UPS 旧数据集双路径全链、分权禁止自审与未收齐结案拒绝均实测通过；`pg_stat_user_tables` 显示 identity/document/audit/dispute/platform 五库真实写入；6 个服务日志 ` ERROR `/`Exception` 命中 0；按手册 `stop` 停容器、未删卷未清库；证据 `reports/.../P6-F/20261229T105931Z/`。**P6 从此无剩余未验项**。
- 2026-12-29 用户指示「按现状收口，在台账标注 ACCEPTED」：P0–P6 阶段状态保持 PASSED，A1–A6 六项未验（性能全量口径、真实 MQ 与 Batch 孤儿恢复、隔离升级/回退演练、500 票吞吐压测、T05 嵌套换租户拦截复核、跨服务同栈端到端正式登记）统一标注 **ACCEPTED** 收口（见上文「未验项收口」表）。ACCEPTED 不等于已验证；如后续获授权补测，按对应验收 ID 重新登记实际结果，不得据此改写为 PASS。收口后无待办批次，push/merge/tag/release 与真实实例部署仍未授权。


## 历史规划检查（保留）

2026-12-29 规划阶段：目录 33 份 Markdown；21 份阶段文件、29 个批次；06 与各 plan 的 J ID 覆盖 923/923，重复 0、缺失 0；链接缺失 0。该检查仅是当时的文档结构记录，已被本轮 P0 实测取代，不作为任何阶段 PASS 依据。
