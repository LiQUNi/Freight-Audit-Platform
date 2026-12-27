# V3-06-B 报告（06-04 / 06-05 / 06-07 / 06-08）

- 授权：用户 2026-12-27 原文“完整授权06阶段，完整完成06所有后才能停止”；V3-06 A→B→C→D 顺序实施，含门禁后本地提交；不含 push/merge/tag/release/部署用户 8086/8087 实例/真实外发/付费模型调用/真实退款。
- 分支 `v3/microservices`；base HEAD `607c9a2`（A 批文档提交；A 实现提交 `1ca523e`）。
- 批次：V3-06-B，状态 PASSED（06-04/06-05/06-07/06-08 全部通过）。
- 证据根：`reports/v3-microservices/V3-06/B/20261227T184200Z/`（`04/`、`05/`、`07/`、`08/`、`verify/`）；工作卡 [V3-06-B-work-card.md](V3-06-B-work-card.md)。
- 隔离环境：`V3Harness` 独立容器标签（`v3-06-05` / `v3-06-07` / `v3-06-08`）与独立端口（55465～55468 / 56865～56868 / 56465～56468 / 8360～8369 / 8460～8469 / 8560～8569），不触碰用户 8086/8087 实例与库；合成数据固定 seed；模型密钥为空；无真实外发与付费调用。

## 1. 交付物

- 演练脚本（B 工具）：`scripts/v3/V3Harness.psm1`（隔离多进程/容器、迁移、普通账号 HTTP 链路、failpoint、日志）、`scripts/v3/Sql.java`、`scripts/v3/migration-recovery-demo.ps1`（06-04）、`scripts/v3/Fault-Matrix.ps1`（06-05）、`scripts/v3/Observability-Check.ps1`（06-07）、`scripts/v3/Compat-Check.ps1`（06-08）。
- 最小源码修复（白名单外，按“失败断言→调用链→必要性→最小范围→补测”记录于工作卡 §6）：
  1. `legacy-host/.../dispute/CaseApplicationService.java`：远程 dispute 拒绝（`DisputeDeniedException`）在核销/结案路径触发 durable `SETTLEMENT_REJECTED` 告警，补齐全远程拓扑的告警与追踪链；`legacy-host/.../CaseWorkflowTest.java` 新增 `remoteSettlementRejectionRaisesDurableAlert`。
  2. `legacy-host/.../web/Alerts.java`：告警恢复预授权增加组织角色 `MANAGER`（`OWNER/ADMIN/MANAGER`），使企业空间可恢复告警且不放宽租户隔离；`CaseWorkflowTest.java` 新增 `alertsResolveAllowsOrganizationManagerRole`。
- 未改 V1～V51 历史迁移；未新增服务/表/依赖；未改 V3 规格与不变量。

## 2. 06-04 迁移与回退演练（B-1）

- 命令：`pwsh -NoProfile -File scripts/v3/migration-recovery-demo.ps1 -Stamp 20261227T184200Z`；退出码 0；证据 `04/summary.json`（`ok=true`，13/13）、`04/environment.log`。
- 输入：V3-00 冻结源库副本 `reports/v3-microservices/V3-00/C/20261226T060401Z/db/restore/audit_r4_preview.dump`（SHA256 `0b189474…`，12781539 字节），在隔离库恢复后经 `postgres_fdw`/`dblink` 只读复制，不修改源库。
- 通过项：源副本恢复 0 错误；五库 fresh 迁移（identity `1`、document `1,2,3,4`、audit `1,2,3,4`、dispute `1,2,3`、platform `51`）；41 对表行数一致；历史平台事件 967=967；identity 行哈希一致（35 行）；原件字节 SHA 一致（`source_document` 75 行、`tariff_candidate_block` 1 行、`tariff_candidate_page` 9 行等）；金额合计一致；跨域引用完整；撤销 `host_runtime` 对已迁移业务表 DML（保留 `audit_event/audit_alert` 与序列 usage）后旧路径写入被数据库拒绝；迁移后新事实只写 identity/document/audit/dispute；五库 `pg_dump` 备份/恢复核对；回退 `*_REMOTE_ENABLED=false` 旧路径只读、不写已迁移表、不产生新事实；重新切回远程无重复。

## 3. 06-05 故障矩阵（B-2）

- 命令：`pwsh -NoProfile -File scripts/v3/Fault-Matrix.ps1 -Stamp 20261227T184200Z`；退出码 0；证据 `05/summary.json`（`allPassed=true`，14/14）、`05/environment.log` 与各服务日志。
- 结果（摘要）：

| 场景 | 结果 | 关键断言 |
|---|---|---|
| identity 停机/恢复 | PASS | 正常 200；停机后会话 503、业务 API 503、公共登录页 200；恢复后 200 |
| 撤权与角色 | PASS | 移除成员 200 后旧会话 API 403；重新加入 200；CASHIER 访问复核/仅复核端点 403 |
| document 停机/恢复 | PASS | 停机后上传 503、合同列表/宿主页面 200；恢复后上传 200、附件清单 1 条 |
| 模型密钥为空无外发 | PASS | `POST /api/tariffs/extract` 503“模型或脱敏组件未配置，请人工录入” |
| audit 停机独立路径 | PASS | audit 停机时合同 503、案件创建/核销 200；恢复后 200 |
| dispute 停机独立路径 | PASS | dispute 停机时案件 503、合同/关系仍 200；恢复后 200 |
| 分块中 kill + PG 重启 + resume | PASS | failpoint `HALT_MID_CHUNK` 进程退出；中途 `RUNNING`、评估 0 行；恢复后 `resume=202`、`COMPLETED`、评估 4=基线 4、无重复评估（按收费修订分组 0 组重复） |
| 最终发布前取消竞争 | PASS | `HOLD_BEFORE_FINAL_PUBLISH` 期间取消 200；终态 `CANCELLED`；取消运行无可见评估（`cancelledVisible=0`）；可建案差额 3=3、无新增/丢失（旧结果仍可见、不发布半批） |
| 并发到账/超额/告警 | PASS | 首笔 200；未收齐提前结案 400 且生成 `SETTLEMENT_REJECTED` 告警；两笔并发半额 `400,200` 净到账 9.12=claim 9.12；超额 0.01 拒绝 400 |
| 冲正重复与结案竞争 | PASS | 结案 1 200；冲正 200；重复冲正 409；案件重开 `IN_PROGRESS`；补收 200；结案 2 200、`CLOSED` |
| Redis shared 配额 fail-closed | PASS | 正常模式 503 拒绝（共享模式未配置）；Redis 停机/恢复/错误策略/丢数据后均 400/503 拒绝，不回退本地额度；`/actuator/prometheus` 200（56859 字节）且无密钥 |
| Rabbit 确认后发送前崩溃恢复 | PASS | failpoint `HALT_AFTER_CONFIRM_BEFORE_SENT` 进程退出；outbox 状态 `SENDING`、`sent_at` 为空；重启后 `SENT`、`COMPLETED`、评估 4=基线 4、无重复 |
| Rabbit 消费完成后未 ACK 重投递 | PASS | failpoint `HALT_AFTER_COMPLETE_BEFORE_ACK` 进程退出；重启后重投递幂等，`COMPLETED`、评估 4=基线 4、无重复 |

- 说明：Rabbit 两个窗口开始前先以正常 Rabbit 模式排空此前 db 模式遗留的 pending outbox，避免旧事件抢占 failpoint；租约使用短租约（3s）验证过期接管，取消场景使用 30s 租约并 8s hold。

## 4. 06-07 可观测与权限（B-3）

- 命令：`pwsh -NoProfile -File scripts/v3/Observability-Check.ps1 -Stamp 20261227T184200Z`；退出码 0；证据 `07/summary.json`（`allPassed=true`，10/10）、`07/environment.log`、`07/prometheus.txt`。
- 通过项：
  - 告警触发/确认/恢复与追踪：提前结案 400 后 OPEN 告警 1 条；`/api/traces?business=<caseId>` 返回 1 条告警（`OPEN`）与 1 条平台事件；dispute 库 `dispute_event` 6 条；平台 `audit_event` 1 条；CASHIER 确认 403、REVIEWER 恢复 403、无 CSRF 403；REVIEWER 确认 200 后追踪 `ACKNOWLEDGED` 且 OPEN 列表不再包含；MANAGER（企业创建者）恢复 200 后追踪 `RESOLVED`。
  - CSRF：无 CSRF 头的写请求 403。
  - 原件下载保护：logistics 下载 200、字节 2508=上传原件、`Content-Disposition: attachment`、`X-Content-Type-Options: nosniff`、`Cache-Control: no-store`；CASHIER 403；匿名 401；另一租户 404。
  - 任务/事件链：上传最小 PDF 返回 200，任务 `QUEUED`，document 库 `document_task`=1、`source_document`=1、`audit_event` 1 条，宿主任务查询 200；`document_outbox` 1 行，audit 库 `audit_document_event_inbox` 1 行（跨服务事件已消费）。
  - 审计链：运行 `COMPLETED`，audit 库 `audit_event` 4 条。
  - 秘密/原文/PII 扫描：22 个服务日志 30741 字节，无内部密钥/数据库密码/模型口令/合成运单与账单号/原始中文表头命中；审计 outbox 仅含不透明 ID/时间/状态列（无 payload/body/raw/secret/token 列），1 行值与文档 outbox 均无敏感命中；`/actuator/prometheus`（ADMIN）200、66118 字节、681 行，无密钥、用户名、运单号或 `@` 命中。
  - 撤权：移除成员 200 后旧会话 API 立即 403。

## 5. 06-08 契约与回退兼容（B-4）

- 命令：`pwsh -NoProfile -File scripts/v3/Compat-Check.ps1 -Stamp 20261227T184200Z -N1Root work/v3-06-n1`；退出码 0；证据 `08/summary.json`（`allPassed=true`，11/11）、`08/environment.log`、`08/n1-build.log`、`08/n1-jars.json`。
- N-1 基线 `8058e97` 经 `git worktree` 在 `work/v3-06-n1` 构建四域 JAR（SHA256：identity `30f01f72…`、document `8a44cf02…`、audit `0141221c…`、dispute `d2c15ba2…`）。
- 通过项：
  - N/N 基线：合同草稿→附件→映射→发布→关系预览/导入/复算→建案→送审→批准→登记→承运商决定→全额到账→结案 `CLOSED`。
  - N-1 identity + N 其余：N-1 identity 健康 UP；已有账号重新登录/切换企业后合同列表 200；新账号注册/登录/建企业/切换/合同列表 200。
  - N-1 document + N 其余：新合同上传附件 200、附件清单 1 条且 ID 匹配（兼容 N-1 附件 ID 形态）、映射 200、原件下载 200 且字节 2508=2508、document `audit_event` 1 条。
  - N-1 audit + N 其余：发布合同、关系导入/复算 `COMPLETED`、可建案差额存在、`audit_event` 4 条；N document 产生的 PDF 任务事件被 N-1 audit 消费（`audit_document_event_inbox` 0→1）。
  - N-1 dispute + N 其余：建案到结案全链 `CLOSED`，`dispute_event` 7 条。
  - 远程模式无双写：宿主库已迁移域表 `audit_run/charge_assessment/dispute_case/source_document/document_task/tariff_rate_attachment/tariff_version/carrier` 均为 0 行（平台 `audit_event/audit_alert` 除外）。
  - 跨库权限：五个运行账号对自身库 CONNECT 5/5，跨库 CONNECT 0（含 `postgres` 库）。
  - 旧调度/seed 旁路关闭：`application.properties` 中 `audit.schedule.enabled` 与 `audit.demo.enabled` 默认 false；远程模式宿主 `audit_run=0`、`carrier=0`。
  - 过渡适配器登记：扫描引用远程开关/远程客户端的宿主类共 26 个，全部在登记清单内，无未登记项。
  - 内部信封：有效 `schemaVersion=1.0` 签名信封 200；篡改请求摘要 401；`schemaVersion=0.9` 400。
  - 宿主回退本地路径（`DOCUMENT/AUDIT/DISPUTE_REMOTE_ENABLED=false`，本地复算调度开启）：合同→附件→发布→关系导入/复算→建案→到账→结案 `CLOSED`；宿主库本地写入 `audit_run=1`、`dispute_case=1`、`source_document=3`。

## 6. 完整离线回归与版本锁（B 证据）

- 命令：`$env:DOCKER_HOST='tcp://127.0.0.1:2375'; .\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"`；退出码 0（`verify/verify.exit` = `exit=0`）；日志 `verify/verify.log`。
- 结果：6 个模块全部通过，共 323 个测试、0 失败、0 错误、8 跳过（跳过均为 legacy-host 既有外部依赖类）；含新增回归 `CaseWorkflowTest.remoteSettlementRejectionRaisesDurableAlert` 与 `CaseWorkflowTest.alertsResolveAllowsOrganizationManagerRole`。各模块汇总：legacy-host 206、document-service 33、identity-service 14、dispute-service 39、audit-service 25、gateway 6。
- 版本锁：`verify/version-lock.json`（实现提交后生成：`head=e302986`，源码树 749 文件，`contentSha256=f2139c82…`；提交前生成记录为 `head=607c9a2`、743 文件、`5075c7aa…`，同一源码内容）。B 批 04/05/07/08 四项证据在最终源码/最终 JAR 上重新执行并通过（04 13/13、05 14/14、07 10/10、08 11/11）。
- 实现提交：`e302986`（9 个文件：2 个最小源码修复 + 1 个测试文件 + 6 个 B 演练脚本；逐文件 stage，`git diff --cached --check` 通过）。

## 7. 结论与遗留

- V3-06-B 四个子项 06-04/06-05/06-07/06-08 全部通过，证据可复现；期间发现并修复 2 个真实缺陷（远程拒绝告警、组织 MANAGER 告警恢复），均已补测并重跑相关真实进程验证。
- 无失败/跳过项被隐藏；B 批未执行真实外发、付费模型调用、真实退款或用户实例操作。
- 下一步：进入 V3-06-C（06-06 性能与容量），按 V3-00 性能画像阈值执行，不降低门槛。
