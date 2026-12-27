# V3-05-D 报告：历史资金事实迁移、对账与单写切换

- 批次：V3-05-D（05 最后一批）。授权与允许路径见[工作卡](V3-05-D-work-card.md)。base HEAD `d2fccb7`。
- 结论：迁移脚本幂等、双向对账 15 项相对差额全 0；撤销宿主写权限后宿主运行账号直写被拒；宿主默认远程，迁移前后读取一致；切换后新案件只落 dispute 服务。

## 1. 迁移对象与方式

| 表 | 迁移内容 | 说明 |
|---|---|---|
| `dispute_case` | 全字段 + `origin='MIGRATED'`、`migration_batch` | LEGACY 行物化 `requested_amount/requested_currency`（取 `shipment_result.recoverable`，A 报告 C1），之后冻结 |
| `confirmed_difference` | 全字段 + `origin='MIGRATED'`、`source_unresolved=true` | 历史行无法重建 assessment 来源快照，显式标记为未解析来源，不伪造 |
| `case_allocation` | 主键、金额、状态、时间原值 | 不做重新分配，不改变占用语义 |
| `carrier_decision` | 认可/驳回与版本原值 | 一案件一回执 |
| `refund_entry` | 到账金额与 `reversal_of` 原值 | 冲正关系原样保留 |
| `claim_registration` | 指纹与案件绑定 | 迁移后历史理赔不可重复登记 |
| `legacy_case_mapping` | 历史状态映射 | 由宿主 `audit_backfill_legacy_cases()` 生成后迁移 |

- 复制用 `postgres_fdw` 同实例跨库 `insert ... select`，不改源库、不落中间文件、不使用超管以外账号执行。
- 全部语句 `on conflict do nothing`，可重复执行；`migration_batch` 记录批次戳。
- 迁移脚本：[migrate.sql](../../../work/v3-microservices/05/migrate.sql)、对账：[reconcile.sql](../../../work/v3-microservices/05/reconcile.sql)、演练入口：[d-run.ps1](../../../work/v3-microservices/05/d-run.ps1)（均为工作区脚本，Git 忽略）。

## 2. 隔离演练（真实多进程 + 真实 PostgreSQL）

容器 `dispute-v3-05-c-pg`（标签 `audit.scope=v5-isolated`，端口 55449），双库 `platform_v3_05_c`（宿主）、`audit_v3_05_c`、`dispute_v3_05_c`；identity 8068、document 8067、audit 8065、dispute 8064、gateway 8169、宿主 8160。**未使用用户 8086/8087 实例**。

演练顺序（全部由脚本执行，失败即停）：
1. 普通账号注册 + 建企业 + 邀请 REVIEWER/CASHIER + 切换企业。
2. 经服务生成历史 LEGACY 案件：样例数据集 → 批次 COMPLETED → 建案 → 函件 → 登记 → 认可 → 全额到账（requested=14.5，paid=14.5）。
3. 回填宿主历史行（隔离演练专用 `copy-legacy.sql`）：把 audit 事实（`dataset/audit_run/shipment_result`）与 dispute 案件事实复制回宿主旧表，并执行宿主 `audit_backfill_legacy_cases()` 生成历史映射——重现“宿主仍是资金域写者”的迁移前状态。
4. 清空 dispute 目标库（模拟新部署），执行迁移。
5. 双向对账；重复执行迁移校验幂等。
6. 撤销宿主 `INSERT/UPDATE/DELETE`，验证运行账号直写被拒。
7. 宿主切 audit+dispute 远程重启，验证迁移后读取与新写。

结果（`reports/v3-microservices/V3-05/C/20261227T133701Z/d-result.json`）：

| 检查 | 结果 |
|---|---|
| 迁移前宿主旧表行数 | `dispute_case`=1、`carrier_decision`=1、`refund_entry`=1、`claim_registration`=1、`legacy_case_mapping`=1 |
| 双向对账 | `missing_cases/unexpected_cases/missing_differences/case_mismatch/missing_allocations/allocation_mismatch/missing_decisions/decision_mismatch/missing_refunds/refund_mismatch/missing_registrations/missing_mappings/relation_claim_delta/allocation_sum_delta/refund_sum_delta` 全 0；`mapping_rows`=1 与宿主一致 |
| 幂等 | 第二次执行后 `origin='MIGRATED'` 案件数仍为 1 |
| 撤权 | 运行账号 `v5c_runtime` 直写 `dispute_case` 返回 `permission denied` |
| 迁移后读取 | 案件详情申诉额=14.5、到账=14.5；`/api/recovery` 待核销=0；案件列表含历史案件 |
| 切换后新写 | 同一批次另一运单建案成功，案件落在 dispute；宿主旧表五行行数全部不变 |
| 进程清理 | 脚本 finally 停应用进程、删隔离容器（`docker ps` 无残留） |

## 3. 覆盖边界（必须与“已完成”区分）

- 演练源集只有 LEGACY 案件：关系型案件在 V3-05-C 之后由 dispute 原生创建，宿主不再产生，`confirmed_difference`/`case_allocation` 的复制语句在本次演练中没有对应行，**未取得行级证据**。已在 §5 列为生产前必做项。
- 演练用“服务生成 → 回填宿主 → 清空目标 → 再迁移”的方式构造源状态，等价于生产“宿主历史行 → 新 dispute”的单向复制；回填脚本本身不是生产脚本，不进入提交范围。
- 生产切换仍需：停写窗口、源库只读校验、真实数据规模下的行数/金额/摘要对账、单写者切换、回退窗口与旧结果可见性验证，全部按 `docs/v3/migration.md` 执行并需单独授权。

## 4. 回归

全量：`$env:DOCKER_HOST='tcp://127.0.0.1:2375'; mvn -B clean verify "-Daudit.testcontainers=true"` → **BUILD SUCCESS**，`Total time 26:11 min`。

| 模块 | 测试 | 失败/错误/跳过 |
|---|---|---|
| legacy-host | 203 | 0 / 0 / 8 |
| document-service | 33 | 0 / 0 / 0 |
| identity-service | 14 | 0 / 0 / 0 |
| audit-service | 39 | 0 / 0 / 0 |
| dispute-service | 18 | 0 / 0 / 0 |
| gateway | 6 | 0 / 0 / 0 |
| **合计** | **313** | **0 / 0 / 8** |

- C 批遗留的 `ReconciliationRabbitHttpTest` `NoClassDefFound` 在干净构建中不复现，确认是增量编译残留，不是源码缺陷。
- 日志：`work/v3-microservices/05/verify.log`（Git 忽略）。

## 5. 生产前必做（未完成，不按已完成计）

1. 在真实历史数据副本上跑同一 `migrate.sql`/`reconcile.sql`，覆盖含 `confirmed_difference`、`case_allocation` 的关系型案件，并核对 `relation_claim_delta`、`allocation_sum_delta`。
2. 关系型案件复制依赖宿主审计侧 `charge_line` 等链路；生产源库自带这些行，演练环境没有，因此该分支需在真实副本上取证。
3. 迁移后 `source_unresolved=true` 的差额需要有产品侧处理口径（是否可申诉、是否展示“来源不可解析”），当前只做标记，未新增业务规则。
4. 宿主旧表与旧本地写路径的退役（删除或降为只读镜像）尚未进行，属后续阶段。

## 6. 提交

- V3-05-B 实现提交 `03b8171`，V3-05-C 实现提交 `d2fccb7`，本批（D）为文档提交（脚本在 `work/` 被忽略，未改源码），SHA 由下一次文档提交补录。
