# V3-01-A 报告：owner/依赖事实与覆盖核对

执行：2026-12-26，只读。对象：V1～V49 迁移、`src/main/java`（104 文件）、V3-00-B 静态清单、V3-00-C fresh DB 计数。原始提取：`work/v3-microservices/01/A/db-facts/`（`tables-columns.txt`、`functions.txt`、`triggers.txt`、`views.txt`、`fk.txt`、`java-usage.txt`）与脚本 `extract-db.ps1`、`map-java-usage.ps1`。交付：[data-ownership](../data-ownership.md)。本批未构建、未运行应用、未连数据库。

## 1. 覆盖核对（V3-01-01）

| 对象 | 分母 | 覆盖 | 口径/差异 |
|---|---|---|---|
| 表 | 58 | 58 全部有 owner+阶段 | 迁移静态 51 + Spring Batch 自动 6 + `flyway_schema_history` 1，与 00-C fresh DB 58 一致 |
| 视图 | 1 | 1（`recovery_balance`→dispute） | — |
| 函数 | 46 | 46（identity 10 / document 8 / audit 25 / dispute 3） | 逐名核对 `functions.txt` |
| 触发器 | 40 名 / 70 实例 | 40 名全部归属（document 12 / audit 24 / dispute 4） | 静态脚本只能提取 37 名，循环内 3 名以 00-B/00-C 名单补齐 |
| 外键 | 79 实例（静态 74 处） | 跨域 13 条逐条替代，域内保留 | V9 复合键重写导致静态处数少于实例数 |
| RLS 策略 | 56 | 按表 owner 随迁 | 身份/告警表动作策略随 identity/本地告警表 |
| 批处理元数据 | 6 表 | 归 audit 本地技术表 | 旧 UPS Batch 路径只在 audit 使用 |

## 2. 关键事实（进入 B/C 的输入）

1. **跨域写**：`ParcelRelationRepository.sourceDocument(...)` 在 audit 域代码内直接 insert `source_document`；`ContractRepository`/`BillCandidateRepository` 直接写 `tariff_candidate(_page/_block)`；`CaseRepository` 直接 JOIN/锁 `charge_line/charge_assessment/audit_run/charge_revision/parcel_shipment`。02/04 必须改为契约。
2. **跨域触发器**：`candidate_usable`（audit `tariff_version` 写入时读 document `tariff_candidate.parse_status`）不能跨库保留，需改成本地快照 + 契约校验。
3. **原件回落**：`source_document.content` / `extraction.raw_bytes` / `tariff_candidate.source_bytes` 三处 `coalesce`；页图/块图在候选子表。02 迁移必须逐件 SHA/字节/页序校验。
4. **混合表**：`bill_candidate`（绑定 vs 复核）、`tariff_rate_attachment`（附件 vs 版本绑定）、`tariff_rate_mapping`（映射 vs 附件）逐列拆分方案见 data-ownership §3；`tariff_candidate/extraction` 当前无人工复核列，整体归 document，复核在 `tariff_field_review`/`tariff_version`。
5. **FIN 反向依赖**：create 同事务读 5 张 audit 表并锁 `charge_line`；`confirmedDifference` 按 charge_line+obligation 唯一；`allocationLimit` 双重限额；submit 重查待调整；payment/reverse/close 锁流水与净到账约束。跨库协议候选见 data-ownership §7，仍 OPEN。
6. **共享技术表**：`audit_event`（12 个 Java 类写）与 `audit_alert` 当前单表多域；目标各服务本地同名表 + Outbox/Inbox。

## 3. 结论与限制

- V3-01-01 的静态/结构断言满足：58 表 + 视图 + 46 函数 + 40 触发器名 + 批处理元数据均有唯一目标 owner 与迁移阶段；混合表逐列；跨域 FK/触发器有替代清单。
- 本批是分析交付，不证明任何迁移可行性与运行时行为；行数/金额/原件摘要对账、单写切换、写后回退演练在 02～05 的迁移批次执行。
- AUTH/FIN 保持 OPEN；未提出产品语义变更，也未获得任何金额/撤权政策批准。
- 已知未知：Spring Batch 表逐列结构未核对；`audit_quota_day` 归属为调用点迁移后的推论（02-C 确认）；身份/告警等 RLS 例外表的最终策略在 02/03 落地。
