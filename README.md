# Java 运费核验与争议复核

2026-12-16：D01～D11已完成，D12进行中（R4-06-01/02/03/05/06通过，R4-06-04未达性能目标）。最近一次完整部署与恢复证据见 `reports/r4/R4-06-05/20261216-033154/` 与 `reports/r4/R4-06-05/20261216-033619/`；留出证据见 `reports/r4/R4-06-03/20261216-083356/holdout.json` 与 `reports/r4/R4-06-03/1797381597981/browser.json`；性能证据见 `reports/r4/R4-06-04/20261216-083000/performance.json`。最终JAR SHA `C44BA761…6BB7`，迁移V25（含账单表CSV/XLSX候选）。

模型默认使用 DeepSeek 的 deepseek-v4-flash。配置 DEEPSEEK_API_KEY、DEEPSEEK_BASE_URL 和 DEEPSEEK_MODEL。密钥通过环境变量提供。

面向物流财务的个人工程项目：将仓库称重、承运合同及账单关联，计算可解释的费用差异，留存证据，再由人工登记争议。实现独立 Java 应用，运行不需要 Python、dbt 或 Airflow。

所有样例为合成数据，发现差额不等于实际退款。

R4 正在按既定的开发及验收约定实施。D01～D11已形成合同审核发布、新收费关系复算、调整补证、案件核销、PDF/DOCX/图片统一上传、账单候选、账单表CSV/XLSX映射、XLSX费率附件、分块批次恢复、业务告警以及部署/恢复的完整链路。D12的权限、留出与交付已通过；性能项目R4-06-04未达目标（结构化导入既有真实HTTP单次1182秒＞120秒、含库单批2924秒＞60秒），两企业各10万票真实HTTP分页与批后混合未执行。未完成的验收项不以本文件或已通过批次代替。

## 现在打开

在[登录页](http://127.0.0.1:8087/login)注册账号并登录。系统自动进入个人工作台。选择“导入中美小包合成样例” → “运行对账” → “查看结果”，进入有争议金额的运单，创建复核记录、编辑和下载函件、登记提交。重登后在“处理历史”查询。

自带数据请在“导入与提取”下载三个模板。合同费率、仓库运单和账单按版本保存，修改时重新导入。

- Docker 版工作台：<http://127.0.0.1:8087>。内部共享空间用户名 `admin`，密码为 `.env` 中的 `ADMIN_PASSWORD`（由首次 `Setup-Compose.ps1` 生成）。审核员 `reviewer`、只读用户 `viewer` 对应同文件的密码。
- 本机 JVM 版：<http://127.0.0.1:8086>。登录密码查看首次初始化后生成的 `work/local-users.json`。两种方式使用独立数据库，导入与审核记录分别保存。
- Jaeger：<http://127.0.0.1:16686>，服务选择 `java-freight-audit`。
- Prometheus：<http://127.0.0.1:9090>，搜索 `http_server_requests_seconds_count` 等指标。

上述端口仅绑定本机。首次进入后点“导入 UPS 合成样例”或“导入中美小包合成样例”，选择版本，点“运行对账”。

## 技术与结构

Java 21、Maven Wrapper 3.9.16、Spring Boot 4.1.3、Spring AI 2.0.3、Spring Batch JDBC、PostgreSQL 16、Flyway、Spring JDBC、Spring Security、Thymeleaf、PDFBox、OpenNLP、OpenTelemetry、Prometheus。

`ingestion` 负责导入、脱敏、模型编排与算术校验；`reconciliation` 为两套确定性规则；`analytics` 负责统计；`batch` 负责事务分段及检查点；`dispute` 负责审核状态；`security`、`web` 为权限和页面。合同作为不可变数据集的一部分保存。

```mermaid
flowchart LR
  A[仓库记录 / 合同 / 承运账单] --> B[不可变数据版本]
  P[文本或文本PDF] --> M[本地脱敏 → AI提取 → 票面回查与算术验证]
  M -->|人工确认且验证通过| B
  M -->|不一致| Q[隔离保存 / 修正]
  B --> C[规则计算 → 每100条事务提交]
  C --> D[成功后发布结果与统计]
  D --> E[证据复核 → 编辑争议函 → 登记提交]
```

## Docker 启动

需要 Docker Desktop 运行。首次准备模型文件执行 `powershell -ExecutionPolicy Bypass -File scripts/Setup-Model.ps1`。

```powershell
cd freight-billing-audit
# 生成或补齐 .env 中缺失的口令（已有值不会被覆盖）
powershell -ExecutionPolicy Bypass -File scripts/Setup-Compose.ps1
docker compose up -d --build
```

默认只绑定 `127.0.0.1:8087`。端口冲突时在 `.env` 增加 `APP_PORT=8099`（或执行 `$env:APP_PORT=8099`），`docker compose up -d` 后访问对应端口。`COMPOSE_PROJECT_NAME` 可让验证实例使用独立项目和数据库卷，不影响已有数据。

开启追踪和指标：将 `.env` 的 `OTEL_ENABLED` 改为 `true`，执行 `docker compose --profile observability up -d --build`。模型密钥可以留空；规则、统计、人工编函和审核可用，AI 提取/生成给出配置提示。

R4的Compose先执行一次性`migrate`服务，以迁移账号升级、初始化账号并授权`freight_runtime`，退出后再启动应用。应用只接收`RUNTIME_DB_PASSWORD`，不持有迁移口令。`Setup-Compose.ps1`会为已有`.env`补齐缺少的`RUNTIME_DB_PASSWORD`并保留原值；修改`.env`不会修改数据库里已初始化的账号口令。

容器镜像内置 tesseract-ocr，并使用与Windows相同的 `tools/tessdata` 冻结语言模型（SHA登记在`config/ocr-lock.json`）。PDF、DOCX、图片与费率XLSX在容器内使用受限进程组执行，超时、内存与磁盘上限和本地一致；没有外部OCR服务依赖。

本机已有Maven环境时也可执行 `powershell -ExecutionPolicy Bypass -File scripts/Build-LocalDocker.ps1`：先测试打包，再用 `Dockerfile.jar` 构建运行镜像。注意完整测试依赖本地 `fixtures/` 样例数据（本仓库未包含）。

数据库使用专用 `java-audit-db` volume。停止使用 `docker compose stop`，启动使用 `docker compose up -d`。不要使用 `down -v`，它会删除数据库。初始化密码写入数据库后，修改 `.env` 不会自动修改数据库账号或已有应用账号的密码。

## 本机 Java 与 IDEA

准备 JDK 21。首次执行下列命令将下载并初始化本项目专用 PostgreSQL 和英文姓名模型；已有库保留。

```powershell
cd freight-billing-audit
powershell -ExecutionPolicy Bypass -File scripts/Setup-Local.ps1
.\mvnw.cmd -DskipTests package
# 完整测试依赖本地 fixtures/ 样例数据（本仓库未包含）
# 一次性迁移/初始化：在用库先完成备份与副本升级核验
powershell -ExecutionPolicy Bypass -File scripts/Initialize-LocalRuntime.ps1
powershell -ExecutionPolicy Bypass -File Start-Local.ps1
```

`Start-Local.ps1` 在后台启动 JVM，日志在 `work/app.log`，进程号在 `work/app.pid`。重新构建前使用 `Stop-Local.ps1` 停止本项目 JVM，数据库保留。

IDEA 打开当前目录的 `pom.xml`，Project SDK 选21，等待Maven导入。执行一次性初始化后，停止后台JVM，执行`scripts/Prepare-Idea.ps1`，在主类`com.example.freightaudit.FreightAuditApplication`的新运行配置中加载`work/idea.env`；不支持环境文件时填入其中环境变量。Working directory设为项目目录，使用`r4-runtime`配置名，避免继承旧`local`配置中的迁移账号和口令。应用会拒绝以表所有者、SUPERUSER或BYPASSRLS身份运行。D11已用同一构建验证JVM启动、登录与运行账号分离；IDEA图形界面按钮本身在无桌面环境中仍未点击验证，按外部阻塞记录。

## 测试、评测与观测

完整回归依赖本地 `fixtures/` 样例数据（本仓库未包含）；仅构建可执行 `.\mvnw.cmd -DskipTests package`。

```powershell
# PostgreSQL 集成测试使用独立测试库；下列参数强制用全新 Testcontainers 数据库
.\mvnw.cmd verify '-Daudit.testcontainers=true'
# 纯规则性能，含预热与3次实测，排除数据库、模型和HTTP
.\mvnw.cmd test '-Dtest=BenchmarkTest' '-Daudit.performance=true'
# 实际浏览器流程（下列Node工具只用于验收，不是应用运行依赖）
npm install --prefix work/browser playwright
node work/browser/node_modules/playwright/cli.js install chromium
# 先在 8089 启动隔离验收实例，脚本会注册两个账号并写入合成数据
node scripts/accept-workspace.mjs
# 已开启 observability 时验证重启、数据库备份/恢复、追踪与指标
powershell -ExecutionPolicy Bypass -File scripts/Verify-Deploy.ps1
```

性能结果不能称作接口 QPS 或生产能力。

真实模型测试默认跳过。配置密钥后，在明确接受模型费用时自行设置 `AUDIT_LIVE_AUTHORIZED=true`，执行 `.\mvnw.cmd test '-Dtest=LiveModelTest'`。它只跑一个合成烟测案例，不能证明独立留出集准确率；默认不执行付费模型调用。

## 业务边界

当前已验证个人空间、多企业成员协作、授权隔离、补收/冲销和分次到账流程；仍是单应用实例的个人工程项目。兼容JSON/CSV/XLSX导入和对账仍全量载入内存，原入口上限2MB；新关系入口已接入PDF/DOCX/图片合同附件、账单PDF/图片/CSV/XLSX与XLSX费率附件，均经人工复核后写入收费事实。批次分块恢复、业务告警与部署/恢复已完成；性能目标未达，不能把功能通过视为容量已达标。无真实承运商提交、自动退款或真实收益证据。

R4本地OCR依赖可执行`scripts/Setup-OcrWindows.ps1`安装并核对SHA。版本和语言模型固定在`config/ocr-lock.json`，不在上传时下载。容器使用镜像内tesseract与同一份冻结tessdata，`config/ocr-lock.json`同时登记Linux引擎版本；同一扫描合同在本地与容器的OCR关键金额一致，文本差异仅来自引擎分词。OCR质量留出已执行（R4-06-03）：40份冻结留出中结构化25/25文档逐字段通过、OCR 15份结构15/15且关键金额与单位100/100、整份全字段12/15（3份为0→O身份串错误，如实保留）、DOCX嵌图20/20、确定性规则40/40；LIVE 30份无模型授权未执行，不以离线结果冒充模型准确率。

仓库内未确认到上游 LICENSE 文件，尚未对本地实现和参考数据做公开再分发授权结论。
