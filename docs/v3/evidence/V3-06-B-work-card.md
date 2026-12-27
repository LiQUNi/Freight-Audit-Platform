# V3-06-B 工作卡（06-04 / 06-05 / 06-07 / 06-08）

## 1. 授权与批次

- 用户 2026-12-27 原文“完整授权06阶段，完整完成06所有后才能停止”：V3-06 A→B→C→D 顺序实施，含门禁后的本地提交；不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。
- 当前批次：V3-06-B（06-04 迁移与回退、06-05 故障矩阵、06-07 可观测与权限、06-08 契约与回退兼容）。
- base HEAD：`607c9a2`（A 文档提交；实现提交 `1ca523e`）；分支 `v3/microservices`；开工工作区仅含本批未跟踪脚本（`scripts/v3/{V3Harness.psm1,Sql.java,migration-recovery-demo.ps1,Fault-Matrix.ps1}`）。

## 2. 允许路径与禁止项

- 允许：`scripts/v3/**`（隔离演练脚本）、`docs/v3/evidence/V3-06-B-*`、`docs/v3/ledger.md`、`docs/v3/delivery/README.md`（B 小节）；若隔离演练暴露真实缺陷，按“失败断言→调用链→必要性→最小范围→补测”记录后做最小修复并重跑对应验证。
- 禁止：触碰用户 8086/8087 实例与库；修改 V1～V51 历史迁移；真实外发/付费模型调用/真实退款；`docker compose down -v` 作用于非本次隔离资源；`git add .`/`-A`；push/merge/tag/release。
- 隔离环境：独立容器标签 `audit.scope=v3-06-05-isolated` 等（`V3Harness`，端口 55465/56865/56465/8360～8369）；合成数据来自 `work/v3/synthetic`（A 批生成器，固定 seed）；模型密钥为空。

## 3. 输入、输出与验收映射

| 子项 | 输入 | 输出/断言 | 验收 ID |
|---|---|---|---|
| B-1 06-04 迁移与回退 | V3-00 冻结源库副本（`reports/v3-microservices/V3-00/C/20261226T060401Z/db/restore/audit_r4_preview.dump`）、五库新拓扑、`roles.sql` 权限 | 副本恢复后按域复制（不改源库）；行数/金额/摘要/原件 SHA 核对；跨库引用核对；撤销 `host_runtime` 业务表 DML 单写切换；迁移后新事实写入 identity/document/audit/dispute；5 库 `pg_dump` 恢复核对；旧路径回退（`*_REMOTE_ENABLED=false`）读 200、无双写；重新切回远程无重复 | 06-04 |
| B-2 06-05 故障矩阵 | 隔离六服务 + RabbitMQ + Redis；`Fault-Matrix.ps1`；audit failpoints | identity/document/audit/dispute 停机 503 与独立路径 200、恢复；撤权/角色变化；audit 分块中 kill + PG 重启后 resume 无半批/无重复；取消与最终发布竞争；Rabbit `HALT_AFTER_CONFIRM_BEFORE_SENT` 与 `HALT_AFTER_COMPLETE_BEFORE_ACK` 恢复；资金并发到账/超额/冲正重复/结案竞争与告警；Redis shared 配额停机/策略错误/丢数据 fail-closed 且无本地回退；模型密钥为空无外发 | 06-05 |
| B-3 06-07 可观测与权限 | 隔离环境 + 已建案件/告警/任务 | 请求/事件/任务/案件按业务 ID 追踪；关键告警触发/确认/恢复（UI/API）；日志/指标/消息无密钥/原文/高基数 PII；权限/撤权/CSRF/原件下载保护 | 06-07 |
| B-4 06-08 契约与回退兼容 | 当前 N（`607c9a2`）与 N-1（`8058e97` 构建 JAR）；契约文档与回退开关 | 每域允许的 N/N-1 与回退组合（identity/document/audit/dispute 旧新互换；宿主回退本地路径）；入口与消费者兼容；无跨域 DB 运行权限、无双写权威、无未登记过渡适配器；旧调度/seed 旁路关闭 | 06-08 |

## 4. 不变量与失败语义

- 迁移只在副本/隔离环境；源库 V3-00 冻结副本只读；单写者切换后旧路径写入被数据库权限拒绝（不可依赖开关自觉）；回退期间不得双写。
- 故障注入使用真实进程 kill/暂停、真实容器停启、真实数据库/队列；不得用 mock 替代基础设施断言；恢复后金额守恒、无重复/超额/半批发布、无跨租户数据。
- 共享配额故障必须拒绝（fail-closed），不得回退本地额度；模型密钥为空时不得产生真实外发。
- 契约兼容以真实 HTTP/消息交互验证；0.9 或篡改信封必须拒绝；旧调度/seed 旁路保持关闭。

## 5. 退出条件

- [x] B-1 迁移/回退演练通过（`reports/v3-microservices/V3-06/B/20261227T184200Z/04/summary.json`，13/13），报告归档。
- [x] B-2 故障矩阵全项通过（`.../05/summary.json`，14/14），报告归档。
- [x] B-3 追踪/告警/秘密/PII/权限检查通过（`.../07/summary.json`，10/10），报告归档。
- [x] B-4 N/N-1 与回退组合通过、旁路关闭核对（`.../08/summary.json`，11/11），报告归档。
- [x] `docs/v3/evidence/V3-06-B-report.md`、ledger §13 更新、逐文件 stage 后本地提交并核实 SHA（实现提交 `e302986`；文档提交由下一批文档提交补录 SHA）。

## 6. 白名单外修复记录（失败断言→调用链→必要性→最小范围→补测）

1. **远程模式下核销/结案拒绝未产生 durable 告警与追踪**
   - 失败断言：06-05 `money` 场景提前结案返回 400，但 `/api/alerts?state=OPEN` 无 `SETTLEMENT_REJECTED` 告警；06-07 无法完成告警触发/确认/恢复链路。
   - 调用链：`CaseApplicationService.payment/close` 只在 `catch (IllegalArgumentException)` 调用 `reject`；远程 dispute 拒绝抛 `DisputeDeniedException`（`RuntimeException`，由 `DisputeRemote.deniedByRemote` 识别），未被捕获。
   - 必要性：06-07 关键告警触发/确认/恢复与 `/api/traces` 可追踪；全远程拓扑下资金拒绝必须留痕。
   - 最小范围：`legacy-host/src/main/java/com/example/freightaudit/dispute/CaseApplicationService.java` 在 payment/close 增加 `catch (RuntimeException)` 且仅 `DisputeRemote.deniedByRemote` 时调用 `reject`；`reject` 改收 `String message`。未改资金/占用语义。
   - 补测：`CaseWorkflowTest.remoteSettlementRejectionRaisesDurableAlert`（匿名 `DisputeRemote` 抛 `DisputeDeniedException`，断言 `audit_alert` 计数 1、`occurrences=2`、`detail.operation=close`）；06-05/06-07 真实进程重跑通过。

2. **告警恢复端点在企业组织空间无可用角色**
   - 失败断言：06-07 企业创建者（`MANAGER`）调用 `POST /api/alerts/{id}/resolve` 返回 403；组织角色仅 `MANAGER/LOGISTICS/REVIEWER/CASHIER/VIEWER`，而 `OWNER/ADMIN` 只存在于个人空间平台角色，企业空间告警无法恢复。
   - 调用链：`legacy-host/src/main/java/com/example/freightaudit/web/Alerts.java` `resolve` 的 `@PreAuthorize("hasAnyRole('OWNER','ADMIN')")` 与 identity 组织角色集合不一致；`SecurityConfiguration` 组织空间仅授予 `ROLE_<organizationRole>`。
   - 必要性：06-07 要求关键告警可触发/确认/恢复；不得以个人空间管理员绕过租户隔离。
   - 最小范围：`resolve` 预授权增加 `MANAGER`（`OWNER/ADMIN/MANAGER`），未放宽 `ack` 或跨租户读取。
   - 补测：`CaseWorkflowTest.alertsResolveAllowsOrganizationManagerRole`（反射断言预授权包含 `MANAGER`）；06-07 真实进程 MANAGER 恢复 200、REVIEWER 恢复 403、CASHIER 确认 403、无 CSRF 403 通过。
