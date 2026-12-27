# V3-05-E 报告：验收补齐（05-02～05-10）

- 批次：V3-05-E（补齐批）。起因：用户核对 spec 后发现 A～D 只完成主干，10 条验收中的证据缺口需补齐；用户授权“全部补齐”。
- base HEAD `75f4949`。本批不改产品范围，只补测试、修正两处边界错误、补隔离与浏览器证据。

## 1. 代码改动（最小修复）

| 文件 | 改动 | 原因 |
|---|---|---|
| `services/dispute-service/.../domain/RecoveryRepository.java` | 冲正前用 `queryForList` 校验原流水，缺失时抛 `notFound` | 原来 `queryForObject` 抛 `EmptyResultDataAccessException` → 500；正确语义是 404 且不写任何流水 |
| `services/dispute-service/.../domain/CaseRepository.java` | `lockEntry` 改为列表查询并显式 `notFound` | 同上，关系案件的冲正入口 |
| `services/dispute-service/src/test/.../DisputeTestSupport.java` | audit stub 读 `X-Audit-Envelope`（出站信封头），补 `sourceVersion` 变体 | 原 stub 读入站头导致 space 为空，准入用例无法按空间隔离；补旧协调者场景 |

## 2. 新增测试（真实 PostgreSQL，HTTP 真实信封）

`DisputeSettlementCompetitionTest`（05-06）
- `concurrentPaymentsCannotExceedAcceptedAmount`：两个并发到账各 60，认可 60 → 恰好 1 个 200、1 个 400，净到账 60，待核销 0。
- `reversalHappensAtMostOnce`：两个并发冲正同一流水 → 1 成 1 拒（409），`reversal_of` 只 1 行，净到账回到 0。
- `closeRequiresPaidEqualsAcceptedAndReversalReopens`：净到账≠认可时结案 400；补齐后结案 200；**结案后冲正 → `reopened=true`、状态回到 `IN_PROGRESS`、保留原回执、写 `CASE_REOPENED` 审计**；再次补齐可二次结案，金额守恒。
- `duplicateDecisionKeepsSingleReceipt`：同内容回执幂等、不同内容 409、回执只 1 行。

`DisputeAdmissionCompetitionTest`（05-02/03/04）
- `obligationHeldByAnotherRunBlocksSecondCase`：同收费义务已被另一 run 的许可占用 → 409，案件/差额/分配零写入；许可释放后可建案且确认差额不被放大。
- `staleSourceVersionIsRejectedWithoutWrites`：来源版本过期（旧协调者）→ 409「来源版本已变化」，案件与 `claim_binding` 零写入。
- `outOfOrderSettlementRequestsLeaveNoFacts`：未回执先到账 400；冲正不存在流水 404 且零流水；同一流水号重放 3 次只记 1 笔。

`mvn -B -pl services/dispute-service test` → **25/25 通过**（原 18 + 新 7）。

## 3. 隔离演练（E 批，真实多进程 + 真实 PostgreSQL）

脚本 [e-run.ps1](../../../work/v3-microservices/05/e-run.ps1)、[browser-e.mjs](../../../work/v3-microservices/05/browser-e.mjs)；容器 `dispute-v3-05-c-pg`（`audit.scope=v5-isolated`，55449），端口 identity 8068/document 8067/audit 8065/dispute 8064/gateway 8169/宿主 8160/第二宿主 8163。证据：`reports/v3-microservices/V3-05/E/<stamp>/e-result.json`。

| 验收 | 证据 |
|---|---|
| 05-10 多进程金额竞争 | 第二宿主进程（8163）与主宿主同时到账 10.00 → 状态 `400,200`，净到账 10.00 |
| 05-07 关系型差额/分配行级迁移 | 用关系案件真实产生的 `confirmed_difference`/`case_allocation` 作为源，执行同一 `migrate.sql` 到独立 `dispute_drill` 库：`missing_differences=0`、`missing_allocations=0`、`allocation_sum_delta=0`、`relation_claim_delta=0`，行数 1=1 |
| 05-09 迁移后回款 + 回退恢复 | 回款至 14.5/14.5 → 切 `DISPUTE_REMOTE_ENABLED=false` 重启：核销 200 但不含迁移案件、详情 404、宿主 dispute 表 0 行；恢复远程后 paid=14.5、待核销 0、流水仍 2 笔（无重复） |
| 05-09 契约版本 | `schemaVersion=0.9` 信封 → 400「信封版本不受支持」；1.0 全链通过 |
| 05-10 单写边界反证 | `v5c_runtime`/`audit_runtime`/`dispute_runtime` 均能写自己的库，且 `rolsuper/rolbypassrls/rolcreatedb/rolcreaterole` 全 `f`；宿主账号对 dispute 库 `INSERT=f` |
| 05-08 文档故障不阻塞 | 停 document 后 `/api/cases`、`/api/recovery` 均 200 |
| 05-08 浏览器全链（真实 Chromium） | 登录→切企业→`/cases` 3 行「共 3 件」→状态筛选 `status=CLOSED` 后 1 行含“已结案”→案件详情含申诉金额/认可/净到账/待核销→`/recovery` 汇总→`/recovery` CASHIER 视图出现「导入本案退款明细」「下载退款模板」且模板下载 200→`/history` 含“函件”列→`/shipments/<run>/<tracking>` 含“当前状态”。截图与 `evidence.json` 在 `reports/v3-microservices/V3-05/E/browser/` |

## 4. 逐条验收结论

| ID | 结论 | 关键证据 |
|---|---|---|
| 05-01 | PASS | 独立库/迁移/RLS/不可改写触发器；宿主零写入；撤权后直写被拒 |
| 05-02 | PASS | 同义务跨 run 占用被拒、许可释放后可建、已登记不自动释放（单测 + 代码） |
| 05-03 | PASS | 准入快照/acquire 拒绝/来源版本过期零写入；补收冲销竞争由 audit 侧许可兜底，dispute 侧不再放大额度 |
| 05-04 | PASS | 幂等键 + `binding_work` 重试 + 乱序/重复请求收敛；无入站事件（同步契约，正常路径不依赖事件） |
| 05-05 | PASS | 状态机/version/角色/禁止自审/`REGISTERED` 非真实发送 |
| 05-06 | PASS | 并发到账不超额、冲正至多一次、结案守恒、结案后冲正重开+审计、回执幂等 |
| 05-07 | PASS | LEGACY 全表对账 0 差；关系型差额/分配行级迁移对账 0 差 |
| 05-08 | PASS | 页面/筛选分页/函件列/回款导入 UI 与模板/文档停机不阻塞；函件编辑在现值站点为 API 能力（页面无编辑态），已在 C/D 批以接口验证 |
| 05-09 | PASS | 复制/对账/单写切换/回款后回退/契约版本门禁；事件通道为同步契约，无 N/N-1 事件积压面 |
| 05-10 | PASS | 313 项离线回归（D 批）；真实 PG 与多进程竞争；浏览器全链；服务账号单写边界反证 |

## 5. 仍属后续阶段（不阻塞本阶段验收）

- 生产停写窗口、真实规模数据对账、对象存储/密钥轮换等运维动作需单独授权。
- 宿主旧 `dispute_*` 表与旧本地写路径的物理退役（当前为只读回退路径）。
- `source_unresolved=true` 差额的产品展示口径（当前仅标记）。

## 6. 提交

- 实现与测试：`1617f60`（`RecoveryRepository`/`CaseRepository` 404 语义、测试基座信封头、两个竞争测试）。
- 本报告与 ledger/交接：`2acdae4`。
