# V3-01-B 报告：本地端口、调用方改接与边界反例

执行：2026-12-26。base `e2fd3830`（`main`）。被测源树=当前工作区（本批业务源码 diff，阶段末统一记录 hash）。定向测试：`BoundaryPortsTest` 3/3、`DocumentTaskTest` 6/6（原 5 + 新反例），均 BUILD SUCCESS。完整离线回归与浏览器在 D 批。

## 1. 改动清单（显式）

| 文件 | 变化 | 原因 |
|---|---|---|
| `boundary/DocumentIntake.java` | 新增端口（受理/状态/最近/取消） | 首链路接收边界 |
| `boundary/ExtractionEvidence.java` | 新增端口（页/块/图片/原件） | 证据读取边界 |
| `boundary/CandidateHandoff.java` | 新增端口（契约/账单候选交接） | worker 不再依赖具体 Repository |
| `boundary/CandidateConfirmation.java` | 新增端口（合同/账单人工确认） | 正式事实只经确认边界 |
| `boundary/IdentityAccess.java` | 新增端口（当前/后台身份） | 身份动作重验入口 |
| `boundary/Local*.java`（5 个） | 新增本地适配 | 委托现有服务/仓库，行为不变 |
| `contract/DocumentTaskWorker.java` | 依赖 `CandidateHandoff`/`IdentityAccess` | 去掉 Contract/BillCandidate Repository 直依赖 |
| `ingestion/BillCandidateImportService.java` | 上传改用 `DocumentIntake` | 接收路径统一走端口 |
| `web/ContractExtraction.java` | 上传/状态/证据改走端口 | 控制器不再持有接收服务/原件仓库 |
| `web/BillCandidates.java` | 确认改走 `CandidateConfirmation` | 确认边界唯一入口 |
| `contract/TariffApplicationService.java` | 草稿建立改走 `CandidateConfirmation` | 合同候选确认经端口 |
| `test/BoundaryPortsTest.java` | 新增静态边界检查 | 01-03 可检查 |
| `test/DocumentTaskTest.java` | 装配端口 + 新反例 + 确认经端口 | 01-02/06 正反例 |

未改：迁移 V1～V49、POM、application 配置、模板/静态资源、计价/复算/案件/核销源码与断言。

## 2. 行为一致性（V3-01-02）

| 关注点 | 证据 |
|---|---|
| 接收幂等 | 同租户同 kind+sha 返回同 taskId（端口与直连两处断言） |
| 原件字节 | `ExtractionEvidence.smallOriginal` 与上传字节逐字节一致；候选页数/方法一致 |
| 任务事务 | 候选、页/块与任务 READY 仍在 `tasks.finish` 同一本地事务 |
| 错误语义 | 端口不新增错误类型；重复/越权/配额错误沿用原异常与 HTTP 映射 |
| 确认 | 账单确认仍走原应用服务；重复确认仍 `IllegalArgumentException`（d07 原断言保留） |
| 身份 | 后台仍按记录发起人重建；撤权 → `CANCELLED/AUTHORIZATION_REVOKED` |

## 3. 边界反例（V3-01-06 本地部分）

| 反例 | 期望/实际 |
|---|---|
| 撤销 `tariff_candidate` 写权限后解析完成 | 任务 `FAILED`、无候选；恢复权限后仍无“READY 且 candidate 为空”的行（实际 0 行） |
| 跨租户读取候选原件/页 | `EmptyResultDataAccessException`（不泄露存在性） |
| 上传者被禁用后再领取 | `CANCELLED/AUTHORIZATION_REVOKED`（与基线一致） |
| 同内容二次上传 | 同 taskId，未重复存原件 |
| 端口静态边界 | 端口不含 JDBC/Repository 类型；只有 `boundary/Local*` 实现端口；worker 不含 Contract/BillCandidate Repository；两个控制器只依赖端口 |

## 4. 结论与限制

- V3-01-02/03 的本地部分与 01-06 的本地正反例满足；仍以 D 批完整离线回归、普通账号浏览器和真实 PG 租户/事务对照为阶段 PASS 条件。
- 本批不实现远程身份/文件服务，不宣称跨服务原子性；`CandidateHandoff` 的注释与契约明确该限制。
- 未新增依赖、未改数据库、未触碰用户实例。
