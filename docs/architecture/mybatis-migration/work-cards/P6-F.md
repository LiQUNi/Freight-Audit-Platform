# 工作卡 P6-F 隔离实例真实普通账号浏览器复验

- 阶段/批次ID、状态：P6 / P6-F；**PASSED**（2026-12-29，浏览器复验 11/11 通过，P6-04 缺口闭合）。
- 用户授权原文/范围：2026-12-29「隔离实例浏览器复验」。仅补齐本阶段已登记的唯一未验项（P6-04 的“真实普通账号浏览器”），在本机隔离 Compose 实例内执行；含门禁通过后的逐文件本地提交。push/merge/tag/release、部署用户实例、真实外发、付费模型、用户 8086/8087 实例与其在用库操作**均未**授权。
- 分支/base HEAD：`v3/mybatis-migration` / `a0dd0b1`（P6-E SHA 补录提交）。用户保护未提交内容（`docs/v3/ledger.md`、`docs/v3/handoff/docker-storage-recovery-20261229.md`、`docs/v3/handoff/mybatis-migration-audit.md`）不覆盖/不暂存/不清理。
- 阶段前置：P6-A～P6-E PASSED；根 reactor 425 运行 0 失败 12 跳过；已构建 JAR（`2026-12-29T18:40~18:44`）晚于全部源码改动，与当前 HEAD 源码同源。
- 业务问题/真实入口→调用者→事务/SQL/下游：本批不新增业务改动。经网关 `http://127.0.0.1:18099` 以普通账号走真实浏览器，验证 P6 迁移后的持久层（MyBatis 全量替换）在真实页面/表单/跳转链路上等价：注册登录 → 合同草稿/费率附件映射/送审/复核/发布 → 仓库与账单 CSV 导入 → 复算 → 结果页 → 差额建案 → 送审/批准 → 登记 → 回执/到账/结案/冲正 → 旧数据集导入与对账 → 多租户隔离与原件下载保护。
- 本批输入/输出、状态/错误/超时/幂等语义：不改任何业务语义、不改 HTTP 契约与页面；只产生运行实例、启动日志、浏览器截图与 evidence.json、容器/账号/库归属核对与结果汇总。
- 数据 owner、受影响契约版本与消费者：无变化；实例使用本批新建的隔离命名卷 `freight-audit-v3_v3-*`。
- 允许文件（显式清单）：
  - `docs/architecture/mybatis-migration/work-cards/P6-F.md`、`docs/architecture/mybatis-migration/ledger.md`
  - 仅在复验失败且根因属本次 P6 变更时，最小修复（先记录失败断言→调用链→必要性→最小范围→补测）
  - 临时脚本仅可写入 `work/v3-microservices/`（不提交）；证据写入 `reports/v3-microservices/mybatis-migration/P6-F/<UTC>/`（不提交）
- 排除项：不改表结构/迁移/RLS/函数/角色授权；不改 HTTP 契约/页面/测试断言；不改 `compose.v3.yml`/`work/v3/compose.env` 之外的环境（如需改配置，必须在本卡记录理由与最小范围）；不 `down -v`、不删卷、不清库；不操作既有 `audit-v3-03-c-pg` 等既有容器/库；不真实外发/付费模型/推送。
- 白名单外必要修复：无预期；若集成失败先判定是否既有基线问题。
- 全局不变量、spec 验收 ID 及映射：P6-04（真实普通账号浏览器；T/G/R/F/Q/P 组离线回归已在 P6-E 完成，本批只补浏览器项）、P6-05（交接与 Git：证据 hash、READY_TO_COMMIT、本地 commit 与 SHA）。
- AUTH/FIN 决策状态：无授权语义变化；复验覆盖分权（禁止自审）、金额占用与核销余额路径，但不新增加固。
- 隔离环境：`docker compose -f compose.v3.yml --env-file work/v3/compose.env`（project `freight-audit-v3`，端口 55506/56806/56406/18099，仅网关发布到 127.0.0.1）；模型密钥为空（`DEEPSEEK_API_KEY=''`、`DOCUMENT_MODEL_KEY=''`）。启动前以 `docker ps`/Compose project/volume/env 核对归属，确认 8086/8087 未被本批占用。
- 基线/失败反例：V3-06 记录同一脚本 11/11、6 个普通账号、双企业；P2/P3/P5 阶段出口的普通账号证据对应同一契约（P6 未改契约）。本批以相同脚本与流程复验，结果必须独立记录，不引用旧成功替代。
- 实施步骤：
  1. 核对 Docker 引擎、端口与 compose 归属；启动隔离栈（`up -d --build`），等待 migrator 全部退出码 0 与运行服务 healthy。
  2. 运行 `node scripts/v3/e2e-delivery.mjs --base http://127.0.0.1:18099 --out reports/v3-microservices/mybatis-migration/P6-F/<UTC>/browser --synthetic work/v3/synthetic`（真实 Chromium、普通账号）。
  3. 补充浏览器人工观察：登录页注册/登录可用、关键页面渲染与截图；核对失败即保留日志与截图，不伪造成功。
  4. 收集 `docker compose ps`、容器标签/卷/库名、`Verify-V3Compose.ps1` 或等价账号断言作为归属证据。
  5. 停止容器（`docker compose stop`，不删卷/不清库），保留证据与日志。
  6. 更新本卡与台账；逐文件 commit（若通过）并补录 SHA。
- 回退：本批无源码变更；回退即停容器并保留卷；不执行 `down -v`。
- 退出条件：P6-04 浏览器项有同源实测证据且失败/跳过如实保留；证据与日志落盘；台账与交接更新；未授权项保持未执行。
- 实际执行记录、tested源/构建/证据hash（执行后填写）：
  - 环境：新建独立 project `freight-audit-v3-p6f`（`-p` 覆盖 compose 顶层 name），`up -d --build` EXIT=0；镜像由当前 HEAD 源码构建的 JAR（`2026-12-29T18:40~18:44`，晚于全部源码改动）重建；仅 gateway 发布 `127.0.0.1:18099`，55506/56806/56406 仅本机绑定；启动前确认 8086/8087/18099 等无监听，既有 `freight-audit-v3`（V3-06）容器保持 Exited 未动。模型密钥为空，无外发/付费调用。
  - 环境核对：`scripts/v3/Verify-V3Compose.ps1 -Project freight-audit-v3-p6f` → **ok=True，9/9 检查通过**（6 个 migrator 退出码 0、6 个运行服务 healthy、运行账号非特权/无表属主/本库 DML 可 CREATE 不可、跨库 CONNECT 被拒、host_runtime 无身份函数执行权、端口与模型开关合规）。
  - 浏览器复验：`node scripts/v3/e2e-delivery.mjs --base http://127.0.0.1:18099 --synthetic work/v3/synthetic` → **ok=true，11/11 检查通过、页面脚本错误 0、10 步、13 张 1366/390 截图、15 组视口横向溢出 0px**；6 个普通账号 + 双企业；覆盖合同 UI 草稿/费率附件逐单元格映射/送审/复核/发布、关系路径导入→复算（可建案 9.12）→建案→送审→批准→登记占用→回执 8.00/1.12→到账 5.00→未收齐结案被拒→到账 3.00→结案→冲正 3.00 重开→再到账→再结案、UPS 旧数据集导入/对账/复核记录/回执/到账/结案、历史记录函件列、多租户隔离（跨租户 404、检索 total=0、队列 404）与费率附件原件保护（owner 200 / 跨租户 404）、只读角色无可写控件。
  - 持久层落库证据（隔离库 `pg_stat_user_tables`，均为浏览器操作经迁移 Mapper 实际写入）：identity `app_user` 6 / `membership` 6 / `invitation` 4(更新 4) / `identity_revocation_epoch` 更新 1340；document `tariff_rate_attachment` 1(更新 1) / `tariff_rate_row` 2 / `source_document` 3 / `identity_envelope_nonce` 78；audit `shipment_result` 16 / `tariff_rate_mapping` 7 / `charge_assessment`·`charge_line`·`input_charge` 各 4 / `reconciliation_resource_lock` 9 / `audit_event` 20；dispute `dispute_case` 2(更新 9，状态机) / `refund_entry` 5 / `carrier_decision` 2 / `claim_registration` 1 / `claim_binding` 1；platform `audit_event` 17。
  - 服务日志：6 个运行服务各 22~32 行，` ERROR ` 与 `Exception` 命中均为 0；postgres 日志中 `permission denied for database` 为 Verify 脚本的负向跨库断言，非故障。
  - 资源处置：`docker compose -p freight-audit-v3-p6f ... stop` 停止全部容器；未 `down -v`、未删卷、未清库（3 个 p6f 命名卷保留）。
  - 证据：`reports/v3-microservices/mybatis-migration/P6-F/20261229T105931Z/`（`summary.txt`、`compose-verify.json` sha256 `58e15ee4f9de2a393150a4c2d58dc6d87f553532209dca3fd348de4438b04e9f`、`e2e-delivery.log` sha256 `0e238ca370f4d860e20ef3da9003ee5269689cc46bd7774794a79502cee5f68e`、`db-write-evidence.txt` sha256 `b56476a930982c64016dcbff5f4bba768744268fe3e881263c5ca10ec233faa1`、`browser/` 13 张截图 + `evidence.json`）。
  - 结论：spec P6-04「真实普通账号浏览器」缺口闭合。P6-04 中真实 MQ 运行期、隔离升级/回退演练、500 票吞吐等同批未执行项，按 2026-12-29 用户决定「按现状收口」在台账「未验项收口」表标注 **ACCEPTED**（A1–A6），不视为已验证。
- Git暂存文件清单、门禁、实际commit或未提交说明：仅暂存 `docs/architecture/mybatis-migration/work-cards/P6-F.md` 与 `docs/architecture/mybatis-migration/ledger.md`（逐文件 `git add --`）；用户保护文件（`docs/v3/ledger.md`、`docs/v3/handoff/*`）未暂存未清理；`reports/`、`work/` 不提交。本地提交 `27181e2`（本行 SHA 由后续文档提交补录，避免自引用）。
- 下一动作/交接：P6 阶段结束（P6-A～P6-F 全部完成）；push/merge/tag/release、真实实例部署与 P7（仓库无 P7 定义）等待用户单独授权。
