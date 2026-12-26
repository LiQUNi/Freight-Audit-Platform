# 工作卡 V3-00-D：证据索引、恢复演练收尾、交接与本地提交

- 阶段/批次ID、状态：V3-00 / V3-00-D，IN_PROGRESS（2026-12-26 起）
- 用户授权原文/范围、提交权限、阶段前置证据：“现在授权完整执行 V3-00 阶段”；A/B/C 已完成（[A](V3-00-A-report.md)、[B](V3-00-B-report.md)、[C](V3-00-C-report.md)），base `493b9b6`。授权含门禁后的本地提交，不含 push/merge/tag/部署/真实外发/收费调用。
- 分支/base HEAD、已有staged/unstaged/untracked保护：`main` / `493b9b6`；工作区仅 `docs/v3/ledger.md` 修改与 `docs/v3/evidence/` 新增；`reports|work|fixtures` 仍被忽略。
- 业务问题、真实入口→调用者→事务/SQL/下游：本批不新增业务行为；验证 V3-00-06 的隔离备份恢复核对（原件/行数/同币种金额/关联/账号）与证据可接续。
- 本批输入/输出、状态/错误/超时/幂等语义：输入=C 批最终隔离库与产物；输出=恢复比对 JSON/指标、`artifacts.sha256`、阶段交接；失败原样记录。
- 数据owner、受影响契约版本与消费者：仅本批新容器 `audit-v3-00-preview-pg`（原 `audit-r4-preview-pg`，label `r4-isolated`，新卷）与其内 `audit_r4_preview`、`audit_r4_restore`；不接触用户 8086/8087、55435、历史 preview 卷、Redis。
- 允许文件（显式清单）、排除项：新增/修改 `docs/v3/evidence/**`、`docs/v3/ledger.md`、`docs/v3/handoff/V3-00.md`、`reports/v3-microservices/V3-00/D/**`、`work/v3-microservices/D/**`；不改业务源码/POM/配置/迁移/测试/既有脚本/历史证据。
- 白名单外必要修复：无。环境适配脚本全部留在 ignored `work/v3-microservices/C/`，未提交。
- 全局不变量、spec验收ID及实际测试/DB断言映射：V3-00-06（隔离备份恢复 + 报告/证据索引/交接可接续）；同时复核 00-01～05 证据与命令、分母一致。
- AUTH/FIN等决策状态、待用户决定项：本批不改协议；AUTH/FIN 仍 OPEN。
- 隔离进程/端口/库/账号/队列/卷归属、模型关闭、敏感信息处理：应用 8096 已停；DB 容器已停；历史容器名已还原；卷 `8f1eb8c4…8417`（本批新建）与历史卷 `236928c7…9858` 分离；无凭据写入仓库。
- 基线/失败反例及原始输入：使用 C 批已测同源库与合成数据；不重建历史失败。
- 实施批次步骤、数据迁移/单写切换/在途任务/新写后回退：①在本批容器内 `pg_dump` → 新库 `audit_r4_restore` 恢复 → 84 项指标比对；②生成 `artifacts.sha256`/`commands.txt`/`summary.md`；③更新台账与阶段交接；④环境还原；⑤逐文件 stage → `diff --cached`/`--check` → 本地提交 → 核验 SHA。
- 退出条件、风险、阻塞与恢复动作：退出=00-06 有可比对证据且 0 差异、文档链接/编号一致、门禁检查通过；风险=恢复库留在已停容器卷内（已文档化，不对外）；阻塞=无。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：恢复 `db/restore/restore-comparison.json`（dump 12,781,539 字节，84 项指标，0 差异）；证据根 215 文件已哈希；被测 JAR `17B9ADAC…2276B`。
- Git暂存文件清单、门禁、实际commit或未提交说明：逐个文件 stage（`docs/v3/ledger.md`、`docs/v3/evidence/V3-00-A/B/C/D-*.md`、`docs/v3/evidence/V3-00-performance-profile.md`、`docs/v3/handoff/V3-00.md`，共 10 文件），`git diff --cached --check` 通过、无密钥、无未授权文件；本地提交 `24278440cb1e161ba144c096b7719f144c85698d`，未 push/merge/tag。
- 下一动作/交接：V3-00 阶段 PASSED 后停止，不进入 V3-01（未授权）。
