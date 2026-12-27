# V3-06-A 批次报告（06-01 / 06-02 / 06-03）

- 阶段/批次：V3-06-A（IN_PROGRESS → 本批完成）
- 授权：用户 2026-12-27 原文“完整授权06阶段，完整完成06所有后才能停止”；含 A→B→C→D 与门禁后的本地提交，不含 push/merge/tag/release/部署用户实例/真实外发/付费模型调用/真实退款。
- 分支与基线：`v3/microservices`，base `8058e97`，工作区开工时干净。
- 工作卡：[V3-06-A-work-card.md](V3-06-A-work-card.md)。
- 实现提交：`1ca523e`（`feat(v3-06): 交付可复现 Compose/IDEA 拓扑与远程费率清单修复`）；提交前暂存树 `dd05c556347c81117f704b9f91ca299673ee22c2`，暂存差异 hash `8e3276a90b5334f2d58e206a062e4a20958809bd`；逐文件 stage，未使用 `git add .`。
- 本报告与台账的文档提交 SHA 由下一批次文档提交补录（不在自身文件记录自身 SHA）。

## 1. 交付内容

### 1.1 新机器可复现的交付拓扑

| 文件 | 作用 |
|---|---|
| `Dockerfile.v3` | 打包已构建 JAR；安装与 `config/ocr-lock.json` 一致的 `tesseract-ocr`（5.5.0），复制锁定的 `tools/tessdata`；按服务分配独立 UID（避免 Linux 文档子进程 `RLIMIT_NPROC` 跨容器共用 UID 挤占）；`/app/work` 对运行用户可写 |
| `compose.v3.yml` | 项目名 `freight-audit-v3`：PostgreSQL 16 / RabbitMQ 4.4.2 / Redis 7 + 五库 migrator（`*_BOOTSTRAP_ONLY=true`，一次性退出 0）→ `roles-migrate` → 六个运行服务（runtime 账号、无表所有权、跨库 CONNECT 已撤销、模型密钥为空、仅 gateway 暴露 `127.0.0.1:18099`）；不发布 8086/8087 |
| `deploy/v3/init-db.sql` | 创建 `identity`/`document`/`audit`/`dispute`/`platform` 五库 |
| `deploy/v3/roles.sql` | 建最小权限运行账号、撤销 PUBLIC、本库 DML/序列/函数授权、平台库只授予 `host_runtime`；校验 `host_runtime` 由宿主 bootstrap 创建 |
| `scripts/v3/New-V3Env.ps1` | 生成 ignored 的 `work/v3/compose.env` 与 `work/v3/idea.env`（随机密钥、隔离端口、runtime 账号），不写入仓库 |
| `scripts/v3/Prepare-V3OcrAssets.ps1` | 按 `config/ocr-lock.json` 锁定修订从公开 `tesseract-ocr/tessdata_fast` 下载 `chi_sim`/`eng` 并校验 SHA256，供新机器准备 `tools/tessdata` |
| `.run/V3 *.run.xml` | 六个服务的 IDEA 运行配置（Application、module、主类、`--spring.config.import=optional:file:work/v3/idea.env[.properties]` 与隔离端口；audit 附 `--audit.authority.url`） |
| `scripts/v3/Verify-V3Compose.ps1` | 9 项检查：migrator 退出 0、runtime 健康、runtime 账号最小权限属性/无表所有权/本库 DML/不可 CREATE、真实跨库连接被拒、`host_runtime` 无身份函数执行权、模型密钥为空、端口隔离、gateway health 与 upstreams UP |
| `scripts/v3/Verify-V3Idea.ps1` | 解析 `.run` XML，核对 JAR MANIFEST `Start-Class`（展开 72 字节折行）与主类，清除同名继承环境变量后按配置参数启动 JVM 并等待健康 UP |
| `scripts/v3/Get-V3VersionLock.ps1` | 输出 Git/运行时/构建属性/迁移文件摘要/契约摘要/各 JAR 摘要/源码树 contentSha256 的版本锁 JSON |
| `scripts/v3/generate-synthetic.mjs` | 独立合成数据生成器（固定 seed `20261227`）：`fixtures/parcel/dataset.json`（48 票/2 账单）、`fixtures/upstream/dataset.json`（16 票 UPS 场景）、`demo/warehouse.csv`、`demo/bills.csv`、`demo/rate-attachment.xlsx`；只写目标目录，不读取 ignored `fixtures/` 或 `work/` 凭据；无标记目录拒绝覆盖 |
| `scripts/v3/e2e-delivery.mjs` | Playwright 浏览器全链（6 账号注册登录、双企业隔离、合同全生命周期与费率映射、关系导入/复算、关系案件与结算、LEGACY 案件与结算、只读角色、1366/390 响应式截图） |
| `docs/v3/delivery/README.md` | 交付运行手册（前置、OCR 资产、版本构建、凭据/合成数据、Compose/IDEA、浏览器全链、B/C/D 报告索引、已知限制） |

### 1.2 最小技术改动（不改产品语义）

- 四个业务服务新增 `bootstrap-only` 一次性迁移模式（`identity.bootstrap-only` / `document.bootstrap-only` / `audit.bootstrap-only` / `dispute.bootstrap-only`，默认 `false`）：migrator 以 owner 账号执行迁移后关闭上下文；document 任务 worker/事件发布与 dispute 绑定重试 worker 在 bootstrap 模式不启动。`DocumentClaimFencingTest` 适配新增构造参数，语义不变。
- 缺陷修复（06-03 浏览器全链发现）：远程模式下 audit 返回的 `attachment_id` 为 JSON 字符串，`TariffRateAttachmentService.list` 直接强转 `UUID` 导致 500；改为兼容 UUID 与字符串，并补回归测试 `RemoteRateAttachmentFacadeTest.listReadsAttachmentIdsFromAuditRemoteJson`（含过渡 audit 桩，验证经摘要批量接口读取且 usable 正确）。

## 2. 验收结果（06-01 / 06-02 / 06-03）

证据目录：`reports/v3-microservices/V3-06/A/20261227T155345Z/`（`work/v3-06-a-stamp.txt`）。

### 2.1 06-01 版本锁与完整离线回归

- 完整离线回归：`.\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"`（`DOCKER_HOST=tcp://127.0.0.1:2375` 隔离中继），`verify.exit=0`，`BUILD SUCCESS`（`verify.log`）。
- 测试分母：legacy-host 204（8 skipped）、document-service 33、identity-service 14、audit-service 39、dispute-service 25、gateway 6；合计 321，失败 0、错误 0、跳过 8（全部在 legacy-host：ApplicationFlowTest / BenchmarkTest / HoldoutDocumentEvalTest / ReconciliationRunTest / LiveDocumentFlowTest / LiveHoldoutTest / LiveModelTest / MixedPersistencePerformanceTest 各跳过 1；原因为需外部模型密钥、真实外部环境或基准数据，非本批新增）。
- 版本锁（`version-lock.json`，在实现提交 `1ca523e` 生成）：Java `21.0.11`、Maven Wrapper `3.9.16`、Node `v24.21.0`、Docker Compose `v5.5.1`；构建 `com.example:freight-audit-platform:1.0.0`，模块 6 个，`java.version=21`、`spring-ai.version=2.0.3`；迁移 `legacy-host` V1～V51 共 51 个合并摘要 `d718fd3f…`，四域迁移与各域独立历史摘要随文件；7 份契约摘要随文件；6 个 JAR SHA256 与字节数随文件；源码树 `trackedFiles=740`，`contentSha256=5e7cc7de38b72f093b133af278bbcc0b68c9f7bae7e7b0649c83ad63b1838327`（与已测源码一致；工作区仅余待提交文档与本批之外的后续脚本）。

### 2.2 06-02 Compose 与 IDEA 可复现运行

- 合成数据：`synthetic-verify.json` 记录 5 个输出文件字节数与 SHA256，并以固定 seed 重新生成到独立目录逐文件比对，`allReproducible=true`；生成器不读取 ignored `fixtures/`、`work/` 凭据或 `tools/` 资产。OCR 资产：`ocr-assets.log` 记录 `Prepare-V3OcrAssets.ps1` 校验通过（`tools/tessdata` 摘要与 `config/ocr-lock.json` 一致）；新机器按 README §3.1 运行该脚本从公开锁定修订获取。
- Compose 隔离栈（`docker compose -p v3-06-a -f compose.v3.yml --env-file work/v3/compose.env`）：`compose-verify.json` 9/9 通过——五个 migrator 退出 0；六个运行服务 healthy；四个域 runtime 角色属性均为 `nosuperuser,nobypassrls,nocreatedb,nocreaterole`、无表所有权、本库 DML/序列/函数可用、无法 CREATE；真实跨库连接被拒（`crossConnect=false`）；`host_runtime` 无身份函数执行权；模型 key 为空且禁用；仅 `127.0.0.1:18099` 暴露，未占用 8086/8087；gateway `/health` UP 且 upstreams 全部 UP。
- IDEA 运行配置：`idea-verify.json` 6/6 通过（identity/document/audit/dispute/legacy-host/gateway）：JAR `Start-Class` 与 `.run` 主类一致，按 `.run` 参数与 `work/v3/idea.env` 启动 JVM 后健康检查均为 200 且非 DOWN。验证前仅停止 Compose 应用容器、复用隔离 PostgreSQL/RabbitMQ/Redis，未触碰用户 8086/8087 实例。
- 清理：验证后执行 `docker compose -p v3-06-a ... down -v --remove-orphans` 并删除临时检查容器 `v3-06-inspect-pg`；无遗留容器。

### 2.3 06-03 浏览器全链

`browser/evidence.json`：`ok=true`，11 项检查全部通过，13 张 1366/390 截图，`overflows` 全 0，`pageErrors` 空。

- 账号与隔离：6 个普通账号注册登录（owner/reviewer/cashier/logistics/viewer/outsider）；企业甲邀请多角色加入，企业乙 owner 仅见本企业数据；outsider 访问企业甲资源 403/不可见；VIEWER 只读（不可写合同/不可建案）。
- 合同全链：LOGISTICS 起草（`#tariff` 表单）→ 上传合成费率 XLSX（document 服务真实 OCR 校验与解析）→ 映射 7 个字段 → 送审 → REVIEWER 复核批准 → MANAGER(owner) 发布。
- 关系与差额：上传合成仓库/账单 CSV → 预览 hash → 确认导入 → 审计/复算 COMPLETED → 可建案差额 `9.12` 可见；关系案件建案（9.12）→ 送审 → 批准 → 登记（产生金额占用）→ 承运商决定认可 8.00/驳回 1.12 → 到账 5.00 → 提前结案被拒（净到账不一致）→ 到账 3.00 → 结案 → 结案后冲正 3.00 重开 → 重复冲正被拒 → 重新到账 3.00 → 再次结案。
- LEGACY 路径：合成 UPS 样例导入（`/upload` → `/tasks` → `/results`）→ 运单详情建案 → 草稿/提交/复核/登记 → `/recovery` 决定与到账 → 结案；`/history` 可见记录。
- 响应式：`/tariffs`、`/relations`、案件、`/results`、`/recovery`、`/history`、只读视图与 `/organizations` 在 1366 与 390 视口均无横向溢出。
- 修复记录（按“断言→调用链→最小修复→补测”）：

| 失败断言 | 调用链定位 | 最小修复 | 验证/补测 |
|---|---|---|---|
| 费率附件上传 503“OCR引擎缺失” | 宿主 `POST /api/tariffs/{id}/attachments` → document `DocumentParser.verifyOcr` 要求 `/usr/bin/tesseract` 版本 5.5.0 且 `tools/tessdata` 摘要匹配 `config/ocr-lock.json` | `Dockerfile.v3` 安装 `tesseract-ocr` 并复制 `config/ocr-lock.json` 与 `tools/tessdata`；新增 `Prepare-V3OcrAssets.ps1` | 重建镜像后上传 200，浏览器费率映射通过；`ocr-assets.log` |
| 费率附件映射前出现“无法读取记录” | 宿主 `TariffRateAttachmentService.list` 远程分支 `(UUID)link.get("attachment_id")`，audit 远程 JSON 返回字符串 | 兼容 UUID/字符串解析 | 新增 `listReadsAttachmentIdsFromAuditRemoteJson` 回归测试；全量 verify 通过；浏览器映射 7 字段通过 |
| 文档 XLSX 任务 FAILED（容器内） | document `DocumentParser` 启动 `prlimit --nproc=256` 子 JVM；镜像默认 `useradd --system` 使六个服务共用同一 UID，线程总数跨容器累加超过 256，子 JVM 无法建线程 | `Dockerfile.v3` 增加 `APP_UID`，`compose.v3.yml` 每服务独立 UID（10101～10106） | 重建后容器内手工复现与浏览器上传均成功 |
| 费率附件 POST 500 `AccessDeniedException: /app/work` | 宿主/文档临时目录在容器 `/app` 下不可写 | `Dockerfile.v3` 建 `/app/work` 并 `chown audit` | 上传成功 |
| 合同表单 `#tariff` 超时 | SPA 仅 `w.manage`（LOGISTICS/ADMIN/OWNER）渲染合同起草；org MANAGER(owner) 无 `manage` | E2E 将起草/费率映射/送审改为 LOGISTICS，复核 REVIEWER，发布 OWNER（符合原权限模型，未改产品权限） | 合同全链通过 |
| 浏览器脚本等待/定位错误（邀请码未刷新、结案/冲正列表与详情竞态、嵌套 `details`、多 `.case-form`） | 仅 E2E 脚本断言与等待条件 | 调整脚本等待为 `#case-detail` 作用域、按金额定位表单、`summary` 取首个；未改产品代码 | 全链通过，11/11 |
| `Verify-V3Idea.ps1` 主类校验误报与 audit 健康超时 | JAR `MANIFEST.MF` 折行导致 Start-Class 截断；PowerShell 7 `Invoke-WebRequest` 对 actuator JSON 返回 `byte[]`，`.Substring` 抛异常被吞 | 展开 manifest 续行；按 `byte[]`/字符串解码响应体 | `idea-verify.json` 6/6 |

## 3. 数据、故障与性能说明

- 本批不执行迁移演练、故障矩阵与性能基准（分别属 B/C 批）；A 批只验证可复现拓扑、版本锁与普通账号浏览器全链。
- 所有运行均为隔离资源（Testcontainers 中继、Compose 项目 `v3-06-a`、端口 55506/56806/56406/18099）；未触碰用户 8086/8087 实例与数据库，未修改 V1～V51 历史迁移，未提交真实文档或凭据。
- 模型调用保持关闭（Compose `DEEPSEEK_API_KEY`/`DOCUMENT_MODEL_KEY` 为空；IDEA `idea.env` 同为空），无付费调用与真实外发。
- 演示数据由合成生成器产生并固定 seed，可复现且不含真实业务信息。

## 4. 已知限制与后续批次

- IDEA 运行配置以“解析 `.run` XML 并启动等价 JVM”验证（本环境无 IDEA GUI 自动化），不等同于 GUI 点击；配置内容与 Compose 环境同源（`work/v3/idea.env` 与 `work/v3/compose.env` 同批随机生成，密码与内部密钥一致）。
- Compose 交付镜像包含 OCR 引擎与锁定 tessdata；可选 NER 模型 `tools/en-ner-person.bin` 仅在启用外部模型脱敏路径时需要，本离线交付不包含（模型关闭）。
- 本批交付脚本中的 B 批演练工具（`V3Harness.psm1`、`Sql.java`、`migration-recovery-demo.ps1`、`Fault-Matrix.ps1`）随 B 批验证后再提交，不在实现提交 `1ca523e` 内。
- 后续：B 批（06-04 迁移/回退、06-05 故障矩阵、06-07 可观测与权限、06-08 契约兼容）、C 批（06-06 性能）、D 批（06-09 复核与收口）。
