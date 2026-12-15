# Java 运费核验与争议复核

2026-12-15：D01“完整合同审核发布”已完成，下一批为D02“新关系输入与确定性复算”。最近一次完整验证为61项0失败0错误（5项按开关跳过），个人/企业浏览器通过。以下部署说明不代表全部R4功能已完成。

模型默认使用 DeepSeek 的 deepseek-v4-flash。配置 DEEPSEEK_API_KEY、DEEPSEEK_BASE_URL 和 DEEPSEEK_MODEL。密钥通过环境变量提供。

面向物流财务的个人工程项目：将仓库称重、承运合同及账单关联，计算可解释的费用差异，留存证据，再由人工登记争议。实现独立 Java 应用，运行不需要 Python、dbt 或 Airflow。

所有样例为合成数据，发现差额不等于实际退款。

R4 正在按既定的开发及验收约定实施。已修复偏远费漏报、跨账单应计费重复增加、运单关联和脱敏绕过；新增数据库租户约束、受限运行账号和统一原件引用。DOCX/图片合同、新财务状态、流式批处理及最终容量验收仍在开发；扫描PDF已可通过现有2MiB兼容入口逐页OCR并人工复核，安装OCR依赖不代表其余格式已交付。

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
# 仅首次且没有 .env 时执行；已有配置不会覆盖
powershell -ExecutionPolicy Bypass -File scripts/Setup-Compose.ps1
docker compose up -d --build
```

开启追踪和指标：将 `.env` 的 `OTEL_ENABLED` 改为 `true`，执行 `docker compose --profile observability up -d --build`。模型密钥可以留空；规则、统计、人工编函和审核可用，AI 提取/生成给出配置提示。

R4的Compose先执行一次性`migrate`服务，以迁移账号升级、初始化账号并授权`freight_runtime`，退出后再启动应用。应用只接收`RUNTIME_DB_PASSWORD`，不持有迁移口令。首次`Setup-Compose.ps1`会生成两个独立数据库口令；已有`.env`需在完成备份与隔离升级验证后准备独立`RUNTIME_DB_PASSWORD`。当前R4的Compose路径尚待最终实启验收。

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

IDEA 打开当前目录的 `pom.xml`，Project SDK 选21，等待Maven导入。执行一次性初始化后，停止后台JVM，执行`scripts/Prepare-Idea.ps1`，在主类`com.example.freightaudit.FreightAuditApplication`的新运行配置中加载`work/idea.env`；不支持环境文件时填入其中环境变量。Working directory设为项目目录，使用`r4-runtime`配置名，避免继承旧`local`配置中的迁移账号和口令。应用会拒绝以表所有者、SUPERUSER或BYPASSRLS身份运行。IDEA图形按钮路径尚未在图形界面中验证。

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

当前已验证个人空间、多企业成员协作、授权隔离、已有补收/冲销和分次到账流程；仍是单应用实例的个人工程项目。兼容JSON/CSV/XLSX导入和对账仍全量载入内存，原入口上限2MB；扫描PDF已可通过兼容入口OCR并人工复核，DOCX、图片和XLSX合同附件尚未接入合同主流程。新收费关系表和迁移映射已经建立，后续阶段将切换新业务服务；不能把建表视为新财务流程或流式容量已经完成。无真实承运商提交、自动退款或真实收益证据。

R4本地OCR依赖可执行`scripts/Setup-OcrWindows.ps1`安装并核对SHA。版本和语言模型固定在`config/ocr-lock.json`，不在上传时下载。现有PDF入口已实现逐页文本提取、扫描页OCR和字段证据复核；OCR质量留出评测、20MiB统一入口及其他格式仍待验。

仓库内未确认到上游 LICENSE 文件，尚未对本地实现和参考数据做公开再分发授权结论。
