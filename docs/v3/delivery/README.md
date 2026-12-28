# V3 交付与可复现运行手册（V3-06）

本手册面向“新机器按文档即可生成独立合成数据、构建并运行 V3 四域拓扑（Compose 与 IDEA 配置）”。所有脚本位于 `scripts/v3/`，编排与镜像位于 `compose.v3.yml`、`Dockerfile.v3`、`deploy/v3/`。**不依赖本机 ignored 的 `fixtures/`、`tools/` 或任何真实凭据**。

## 1. 前置

- JDK 21（`java -version` 为 21；`mvnw.cmd` 使用 Maven Wrapper）。
- Docker Desktop（Compose v2）。本仓库历史自动化测试通过 `DOCKER_HOST=tcp://127.0.0.1:2375` 中继使用 Testcontainers；直接使用 Docker Desktop 时可不设。
- Node.js 20+（用于合成数据生成与浏览器演示）。浏览器演示需要 Playwright Chromium：
  - 本机若已有 `work/browser/node_modules/playwright` 会直接复用；新机器执行 `npm --prefix work/browser install playwright && npx --prefix work/browser playwright install chromium`。
- 端口：默认使用隔离端口 `55506`(PG)、`56806`(RabbitMQ)、`56406`(Redis)、`18099`(网关)；IDEA 本地 JVM 使用 `18086/18095/18096/18097/18098/18099`。均避开既有 `8086/8087` 实例。

## 2. 版本与构建

```powershell
# 全量离线回归（0 失败/错误；跳过项在报告中逐项列出）
.\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"

# 仅构建可执行 JAR（Compose 镜像只打包 JAR）
.\mvnw.cmd -B -DskipTests package
```

版本锁（git HEAD、依赖、迁移版本、契约、JAR SHA）由证据报告记录：`docs/v3/evidence/V3-06-A-report.md`。

## 3. 生成隔离凭据与合成数据

```powershell
# 生成 work/v3/compose.env 与 work/v3/idea.env（随机凭据，不打印、不提交）
.\scripts\v3\New-V3Env.ps1

# 生成独立合成数据（不读取本机 ignored fixtures/）
node scripts/v3/generate-synthetic.mjs --out work/v3/synthetic
```

产出：
- `work/v3/synthetic/fixtures/parcel/dataset.json`：中美小包旧数据集样例（48 票、2 张账单、含多收/偏远/取消标签/正常行）。
- `work/v3/synthetic/fixtures/upstream/dataset.json`：原版 UPS 数据集样例（16 票、费率卡、分区、燃油周、未授权附加费与重复账单）。
- `work/v3/synthetic/demo/warehouse.csv`、`bills.csv`、`rate-attachment.xlsx`：新关系路径与费率附件提取演示数据。

> 冻结样本保护：生成器拒绝覆盖非本生成器创建的既有 `fixtures/` 目录（`--out fixtures` 且无标记文件时报错退出）。

## 3.1 容器文档解析的 OCR 资产

文档解析（含费率 XLSX 任务）启动前会按 `config/ocr-lock.json` 校验 OCR 引擎与语言模型摘要。镜像内安装 `tesseract-ocr`（基础镜像仓库 5.5.0，与锁定引擎版本一致）并复制 `tools/tessdata`；新机器先运行：

```powershell
.\scripts\v3\Prepare-V3OcrAssets.ps1
```

该脚本按锁定修订从公开 `tesseract-ocr/tessdata_fast` 下载 `chi_sim`/`eng` 到 `tools/tessdata` 并校验 SHA256，不依赖本机已有 ignored 资产。模型调用仍保持关闭，不产生真实外发。

## 4. Compose 隔离运行（migrator → roles → runtime）

```powershell
docker compose -f compose.v3.yml --env-file work/v3/compose.env up -d --build
.\scripts\v3\Verify-V3Compose.ps1
```

启动顺序与账号模型：
1. `postgres` 初始化 5 个库：`identity`、`document`、`audit`、`dispute`、`platform`（各自独立 Flyway 历史）。
2. 五个一次性 migrator（`identity-migrate`、`document-migrate`、`audit-migrate`、`dispute-migrate`、`host-migrate`）以 owner 账号运行迁移，`*_BOOTSTRAP_ONLY=true` 完成后关闭上下文并退出（退出码 0）。
3. `roles-migrate` 创建各域运行账号（`identity_runtime`、`document_runtime`、`audit_runtime`、`dispute_runtime`；`host_runtime` 由宿主引导创建），授予本库最小 DML 权限，撤销 `PUBLIC` 的跨库 CONNECT，并核对 `host_runtime` 不持有身份函数执行权。
4. 运行服务仅用本域 runtime 账号启动（`*_DB_ALLOW_OWNER=false`，非 owner/superuser/BYPASSRLS），`legacy-host` 以 `AUDIT_REMOTE_ENABLED=true`、`DISPUTE_REMOTE_ENABLED=true`、`DOCUMENT_REMOTE_ENABLED=true` 经网关对外。
5. 模型关闭：`DEEPSEEK_API_KEY=''`、`DOCUMENT_MODEL_KEY=''`；不产生真实外发或付费调用。

验证要点（`Verify-V3Compose.ps1` 输出 `work/v3/compose-verify.json`）：
- migrator 退出码全 0；运行服务 running/healthy。
- 运行账号属性 `f,f,f,f,t`（非 super/bypassrls/createdb/createrole、可登录）；不拥有任何表；本库可 DML、不可 `CREATE`；对他域库 `CONNECT=false`。
- 以运行账号真实连接他域库被拒绝（permission denied），本域库可连接。
- `host_runtime` 对 platform 库身份/登录/会话相关函数无 EXECUTE。
- 仅网关（18099）与基础设施端口发布到 `127.0.0.1`，无 8086/8087。

常用操作：

```powershell
docker compose -f compose.v3.yml --env-file work/v3/compose.env ps
docker compose -f compose.v3.yml --env-file work/v3/compose.env logs --tail=100 audit
# 清理本次隔离资源（会删除本次命名卷）
docker compose -f compose.v3.yml --env-file work/v3/compose.env down -v
```

## 5. IDEA 运行配置（`.run/V3-*.run.xml`）

- 配置名：`V3 Identity Service`、`V3 Document Service`、`V3 Audit Service`、`V3 Dispute Service`、`V3 Legacy Host`、`V3 Gateway`。
- 每个配置通过 `PROGRAM_PARAMETERS` 传入 `--spring.config.import=optional:file:work/v3/idea.env[.properties] --server.port=18xxx`；凭据只保存在 ignored `work/v3/idea.env`。
- 使用步骤：先完成第 3 步生成 `idea.env`，并让 Compose 完成迁移与建号（`docker compose ... up -d` 后 `docker compose ... stop identity document audit dispute legacy-host gateway`，仅保留 postgres/rabbitmq/redis），再在 IDEA 依次启动 Identity → Document → Audit → Dispute → Legacy Host → Gateway。
- 非 GUI 等价校验：`.\scripts\v3\Verify-V3Idea.ps1 -OutFile work/v3/idea-verify.json`，解析 `.run` XML，核对模块 artifactId 与 JAR `Start-Class`，清空同名继承环境变量后仅按 `PROGRAM_PARAMETERS` 启动 JVM，等待健康端点 UP。
- **GUI 限制**：自动化环境未执行 IDEA 图形界面按钮点击；以 XML 解析 + 同参数 JVM 启动 + 健康端点作为配置可运行证据，GUI 点击留待人工复核。

## 6. 普通账号浏览器全链演示

```powershell
node scripts/v3/e2e-delivery.mjs --base http://127.0.0.1:18099 --out reports/v3-microservices/V3-06/A/browser --synthetic work/v3/synthetic
```

流程（真实 Chromium，普通账号）：
1. 6 个普通账号注册/登录；企业甲（管理员/审核/物流/核销/只读）邀请加入并切换空间；企业乙独立创建。
2. 合同：UI 填写草稿 → 上传费率附件 XLSX 并逐单元格映射 7 项费率 → 送审 → 审核复核 → 发布。
3. 新关系路径：上传仓库/账单 CSV → 预览 → 复算 → 确认差额 9.12 可建案 → 建案 → 送审 → 批准 → 登记（金额占用）→ 回执认可 8.00/驳回 1.12 → 到账 5.00 → 提前结案被拒 → 到账 3.00 → 结案 → 冲正 3.00 重开 → 再到账 3.00 → 再次结案。
4. 原版 UPS 旧数据集路径：导入合成样例 → 运行对账 → 结果页 → 运单详情创建复核记录 → 草稿 → 提交 → 回执 → 到账 → 结案 → 历史记录函件列。
5. 多租户隔离与原件保护：企业乙看不到/读不到企业甲案件、队列、合同；跨租户下载费率附件原件被拒；所有者可下载。
6. 只读成员无写控件；1366 与 390 视口关键页面无横向溢出并留存截图。

## 7. 故障恢复、并发与权限反证演示

### 7.1 正常演示（06-03）

见 §6 与 `scripts/v3/e2e-delivery.mjs`；证据 `docs/v3/evidence/V3-06-A-report.md`、`reports/v3-microservices/V3-06/A/20261227T155345Z/browser/evidence.json`（11/11、13 张 1366/390 截图、页面错误 0）。

### 7.2 故障恢复演示（06-04 / 06-05）

```powershell
# 06-04 迁移/备份恢复/回退（隔离容器，不触碰用户实例）
pwsh -NoProfile -File scripts/v3/migration-recovery-demo.ps1 -Stamp <stamp>
# 06-05 四域停机、撤权、模型关闭、分块 kill+PG 重启+resume、Rabbit 确认/ACK 窗口
pwsh -NoProfile -File scripts/v3/Fault-Matrix.ps1 -Stamp <stamp>
```

证据与逐项断言见 `docs/v3/evidence/V3-06-B-report.md` §2～§3（04 13/13、05 14/14）。模型调用保持关闭（本地 loopback 桩验证隔离，无外发/付费）。

### 7.3 金融并发与权限反证（06-05 / 06-07 / 06-08）

- 并发到账半额 `400,200` 净到账=claim、未收齐提前结案 400 并触发 `SETTLEMENT_REJECTED` 告警、超额 0.01 拒绝、冲正重复 409 与结案重开、发布前取消旧结果可见且无半批：见 `Fault-Matrix.ps1` 与 B 报告 §3。
- 告警触发/确认/恢复、追踪、CSRF、角色分权（CASHIER 不可复核/确认告警）、撤权立即 403、原件下载保护、日志/指标/消息无密钥原文 PII：`scripts/v3/Observability-Check.ps1`，证据 B 报告 §4（10/10）。
- N/N 与四域 N-1 互换、宿主本地回退、远程无宿主双写、跨库 CONNECT 0、旧调度/seed 旁路关闭、26 适配器登记、篡改/0.9 信封拒绝：`scripts/v3/Compat-Check.ps1`，证据 B 报告 §5（11/11）。

### 7.4 性能资源报告（06-06）

见 `docs/v3/evidence/V3-06-C-report.md`（按 `V3-00-performance-profile.md` 冻结口径：单体/四服务、1/2/4 复算 worker、文档故障隔离、固定总资源与增配资源分开、3 轮原始数据）。复现：

```powershell
pwsh -NoProfile -File scripts/v3/Performance-Check.ps1 -Topology monolith -Stamp <stamp>
pwsh -NoProfile -File scripts/v3/Performance-Check.ps1 -Topology four -Stamp <stamp>
.\mvnw.cmd -B -o test -pl legacy-host "-Dtest=BenchmarkTest" "-Daudit.performance=true" "-Daudit.testcontainers=false" "-Dsurefire.failIfNoSpecifiedTests=false"
```

### 7.5 合成数据准备（无需真实密钥）

见 §3：`New-V3Env.ps1` 生成 ignored 随机凭据、`generate-synthetic.mjs` 固定 seed 20261227 生成独立合成 CSV/XLSX/旧数据集、`Prepare-V3OcrAssets.ps1` 按 `config/ocr-lock.json` 下载校验 OCR 资产；模型密钥为空，不读取 ignored `fixtures/` 或真实业务数据。

## 8. 性能资源报告与最终交付

- 性能资源报告：`docs/v3/evidence/V3-06-C-report.md`。
- 最终复核、证据摘要/哈希/秘密扫描/许可、事实简历、已知限制：`docs/v3/evidence/V3-06-D-report.md` 与 `docs/v3/evidence/V3-06-D-work-card.md`；交接：`docs/v3/handoff/V3-06.md`。

## 9. 已知限制

- 离线合成演示使用 CSV/XLSX，不调用外部模型；PDF/图片 OCR 的引擎与语言模型已按 `config/ocr-lock.json` 装入镜像（新机器运行 `Prepare-V3OcrAssets.ps1` 获取 tessdata）；可选 NER 模型 `tools/en-ner-person.bin` 仅在启用外部模型脱敏路径时需要，不属于本离线演示镜像。
- 仓库历史单测/集成测试仍依赖开发机 `fixtures/` 完整样本（基线 README 已说明）；V3 交付演示路径已用生成器脱离该依赖。
- IDEA 图形界面按钮点击未在自动化环境执行（见第 5 节）。
- Compose 为隔离演练编排：数据库容器未设置 CPU/内存上限，性能对照的资源配置口径以 `V3-06-C-report.md` 为准。
- 性能与容量边界：100k 四服务导入确认约 24 分钟；100k 同步提交超过网关默认 15s 响应超时需走宿主直连或另行容量决策；1/2/4 执行进程扩容非线性；单 broker/单 DB 不宣称 HA 或生产容量。
- 模型全程关闭/本地挂起桩，不宣称模型准确率/真实成本；未接真实承运商，不宣称真实送达/追回；生产停写切换、宿主旧表与旧本地写路径退役未执行。
- B 批 04/05/07/08 证据生成于 `e302986`，C 批改动为性能配置与 V5 增量索引，影响评估见 `V3-06-D-report.md` §1.1；C 单体证据生成于 audit 专属修复前（单体不加载 audit-service，host 超时默认不变）。
