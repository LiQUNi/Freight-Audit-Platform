# 工作卡 V3-01-B：首条链路的本地端口与边界反例

- 阶段/批次ID、状态：V3-01 / V3-01-B，IN_PROGRESS → READY_TO_COMMIT（全阶段门禁在 D）
- 用户授权原文/范围、提交权限、阶段前置证据：“现在授权完整执行 V3-01 阶段”；前置 A 批 [报告](V3-01-A-report.md) 与 [data-ownership](../data-ownership.md)。授权含阶段门禁后本地提交，不含 push/部署/外发。
- 分支/base HEAD、已有staged/unstaged/untracked保护：`main` / `e2fd3830`；开工干净；A 批新增文档未暂存。
- 业务问题、真实入口→调用者→事务/SQL/下游：`ContractExtraction`/`BillCandidates` 上传与证据、`DocumentTaskWorker` 解析完成后创建候选（tasks.finish 同事务）、账单确认写收费事实；直接依赖 Contract/BillCandidate Repository 与 DocumentTaskService。
- 本批输入/输出、状态/错误/超时/幂等语义：输入=现有实现；输出=5 个端口 + 5 个本地适配 + 调用方改接端口；接收幂等（space+kind+sha）、确认幂等/重复拒绝、交接失败 FAILED 无候选、撤权任务 CANCELLED 语义不变。无远程调用。
- 数据owner、受影响契约版本与消费者：owner 不变；契约方向见 [document-intake-and-evidence](../contracts/document-intake-and-evidence.md)、[extraction-review-import](../contracts/extraction-review-import.md)。
- 允许文件（显式清单）、排除项：新增 `src/main/java/com/example/freightaudit/boundary/*.java`、`src/test/java/com/example/freightaudit/BoundaryPortsTest.java`；修改 `DocumentTaskWorker.java`、`BillCandidateImportService.java`、`ContractExtraction.java`、`BillCandidates.java`、`TariffApplicationService.java`、`DocumentTaskTest.java`。排除：迁移、POM、配置、页面模板、计价/案件/核销逻辑。
- 白名单外必要修复：无。构造签名变化只为接线端口。
- 全局不变量、spec验收ID及实际测试/DB断言映射：V3-01-02（首链路经小接口，金额/状态/证据/错误/事务与 00 一致）、01-03（端口无 Repository/JDBC、无循环、调用者只依赖端口）、01-06 本地正反例。映射：`BoundaryPortsTest`（静态边界）、`DocumentTaskTest`（原 5 方法 + 新反例）。
- AUTH/FIN等决策状态、待用户决定项：AUTH/FIN 仍 OPEN；本批不实现远程身份，不改撤权语义。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：Testcontainers 临时 PG（本机 Docker 29.8.2，经本批 TCP→npipe 转发）；模型关闭；无凭据入库。
- 基线/失败反例及原始输入：合成 PDF/PNG/DOCX、合成仓库/账单数据；不触碰 8086/8087/55435/历史卷。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：①定义端口；②本地适配委托现有实现；③改接 worker/controllers/service；④补静态边界与 DB 反例；⑤定向测试。无迁移/切换。
- 退出条件、风险、阻塞与恢复动作：退出=定向测试通过、行为不变、无新增远程依赖；风险=构造签名影响测试装配（已同步）；阻塞=无。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：`BoundaryPortsTest` 3/3；`DocumentTaskTest` 6/6（含新反例），BUILD SUCCESS；被测源树=当前工作区（base+本批 diff，hash 在 D 批统一记录）。
- Git暂存文件清单、门禁、实际commit或未提交说明：随阶段门禁统一逐文件 stage，未单独提交。
- 下一动作/交接：C 批契约/ADR/迁移/构建冻结。
