# 国际小包智能运费审计与索赔平台

面向跨境物流财务的多租户运费审核系统。关联仓库称重与交运记录、承运合同费率和账单收费，自动复算应收运费、识别可解释的收费差额，并通过人工复核、索赔登记、回执和分次到账核销形成业务闭环。

**当前版本：V3 微服务演进（2026-12-28）**。V3-00～V3-06 已完成并通过阶段验收，四个业务服务、统一访问入口和过渡页面宿主已落地；验证范围为本地隔离环境及合成数据，**不代表生产上线或旧单体已彻底退役**。详细状态以 [V3 台账](docs/v3/ledger.md) 为准。

## 业务功能

- **身份与多租户协作**：个人空间、企业及成员邀请、角色分权、撤权、租户隔离与操作审计。
- **文档接入与 AI 辅助提取**：合同、账单、PDF/DOCX/图片、CSV/XLSX 及费率附件接入；原件保存、受限解析/OCR、候选提取、证据定位和人工复核。模型可关闭，不影响规则核验和人工流程。
- **运费核验**：合同草稿、费率映射、送审和发布；关联仓库记录、账单及收费修订，支持中美小包和兼容 UPS 数据集路径、补收冲销、确定性计价与差额分析。
- **异步复算**：持久任务分发、分块计算、断点续算、取消和结果发布，保留历史结果与计算证据。
- **争议与追偿**：差额资格校验、建案、送审、审批、函件编辑下载、提交登记、承运商回执、分次到账、冲正、重开与结案；限制重复占用和超额核销。

```mermaid
flowchart LR
    A[仓库记录 / 合同 / 承运账单] --> B[解析与候选 / 人工确认]
    B --> C[正式事实与合同版本]
    C --> D[异步运费复算]
    D --> E[已发布差额与证据]
    E --> F[索赔资格检查 / 人工审批]
    F --> G[登记 / 回执 / 到账核销]
    G --> H[冲正或结案]
```

文档候选不等于正式合同，结果发布不等于允许索赔，登记不等于实际送达，差额也不等于已退款；系统不自动向真实承运商发送索赔。

## V3 系统架构

采用 Maven 多模块、独立服务进程与数据库。保留中文 Thymeleaf 页面和兼容 URL，HTTP 内部契约与 RabbitMQ 事件用于跨域协作，不以共享 Repository 或跨库 SQL 代替服务边界。

```mermaid
flowchart TB
    U[浏览器] --> G[gateway]
    G --> H[legacy-host 页面与兼容 facade]
    G --> I[identity-service]
    G --> D[document-service]
    H --> I
    H --> D
    H --> A[audit-service]
    H --> C[dispute-service]
    D -->|候选事件| MQ[RabbitMQ]
    MQ -->|幂等接收 / 复算任务| A
    A <-->|来源守卫 / 索赔准入| C
    I --> ID[(identity)]
    D --> DD[(document)]
    A --> AD[(audit)]
    C --> CD[(dispute)]
    H --> PD[(platform)]
```

图中省略各业务服务对身份 authority 的独立验证、模型配额及其他技术协作连线。

| 模块 | 业务职责与数据权威 | 数据库 / Flyway |
| --- | --- | --- |
| [identity-service](services/identity-service/) | 用户、个人空间、组织、成员、角色、会话及撤权 | identity / V1 |
| [document-service](services/document-service/) | 原件、文档任务、解析/OCR、提取候选及证据 | document / V1～V4 |
| [audit-service](services/audit-service/) | 正式合同与费率、交运/收费事实、复算、检查点与结果发布 | audit / V1～V5 |
| [dispute-service](services/dispute-service/) | 差额确认与占用、案件、回执、到账、冲正与核销余额 | dispute / V1～V3 |
| [gateway](services/gateway/) | 统一访问入口、代理转发及健康检查 | 无业务库 |
| [legacy-host](legacy-host/) | Thymeleaf 页面、聚合、历史兼容与受控回退 | platform / V1～V51 |

本地 Compose 使用一个 PostgreSQL 实例承载五个独立数据库。各域拥有独立迁移历史和最小权限运行账号；隔离演练已验证跨库 CONNECT 拒绝、FORCE RLS 与单写切换。宿主仍保留旧表、历史读取及回退适配，生产旧写路径退役尚未执行。

## 核心技术设计

| 业务问题 | 实现机制 |
| --- | --- |
| 多企业数据隔离与越权 | Spring Security、Session/CSRF、服务端身份重验、各域独立授权、PostgreSQL RLS 与同租户关联约束 |
| 文档解析和模型故障影响正常业务 | 独立 document 服务、持久任务、受限 OCR/解析、脱敏、人工确认及候选事件交接 |
| 异步复算重复分发、进程崩溃 | Transactional Outbox、RabbitMQ、确认与重投递、消费幂等、租约与 fencing token |
| 长批次中断或结果不完整 | 输入闭包、源事实守卫、每 500 票分块与 checkpoint 原子提交、完整发布及取消前旧结果可见 |
| 跨库收费调整与索赔竞争 | 版本化来源守卫与索赔准入协议；差额占用、核销流水及审计在 dispute 本地事务内约束，不依赖陈旧事件放行 |
| 多实例模型配额超用 | 可选 Redis Lua 原子计数及 PostgreSQL 配额日控制记录；共享模式故障时拒绝受保护模型调用，而非降级为每实例额度 |
| 复杂写入与读模型维护 | 业务读写统一由各服务自有 MyBatis Mapper 承担（语句短名全局唯一，含批量、行锁、`returning`、checkpoint 与事务敏感写入）；Spring JDBC 仅保留在启动角色探针、运行期授权、租户连接代理与 MyBatis 类型处理器等基础设施；保留数据库约束和 BigDecimal 金额口径 |

持久层统一迁移已完成（P0–P6，2026-12-29）：923 条原 JDBC 位置全部归属批次完成迁移或进入批准白名单，业务类 JDBC 残留为 0；迁移后根 reactor 离线回归 425 个测试运行、0 失败、12 跳过。性能全量口径等未验项按用户决定标注 ACCEPTED（不等于已验证），详见 [持久层迁移文档](docs/architecture/mybatis-migration/README.md) 与 [迁移台账](docs/architecture/mybatis-migration/ledger.md)。

### 技术栈

| 层次 | 技术 |
| --- | --- |
| 后端 | Java 21、Spring Boot 4.1.3、Spring Security、Spring Batch、Maven Wrapper 3.9.16 |
| 数据 | PostgreSQL 16、Flyway、MyBatis 4.1.0（Spring Boot starter，业务读写）、Spring JDBC（仅基础设施例外白名单） |
| 消息和共享配额 | RabbitMQ 4.4.2（V3 Compose）、Redis 7（按需共享模型配额，不作通用业务缓存） |
| AI 与文档 | Spring AI 2.0.3、PDFBox、OpenNLP、Tesseract OCR；可配置外部模型 |
| 页面 | Thymeleaf、HTML、CSS、JavaScript |
| 观测与交付 | Actuator、Micrometer、Prometheus、OpenTelemetry、Docker Compose、IDEA |
| 测试 | Maven、JUnit、Testcontainers、Playwright Chromium |

版本以 [根 POM](pom.xml)、各模块 POM 和 [V3 Compose](compose.v3.yml) 为准。模型默认配置为 DeepSeek 的 deepseek-v4-flash（宿主使用 DEEPSEEK_MODEL，document 使用 DOCUMENT_MODEL）；隔离演示的模型密钥为空，真实模型调用需单独授权。

## 快速运行 V3（推荐）

以下命令为**独立本地演示**，默认不接触历史 8086/8087 实例、不调用付费模型。需要 JDK 21、Docker Desktop、Node.js 20+；在仓库根目录运行。先确认端口、Compose project 与卷属于本次隔离环境。

```powershell
# 生成隔离环境凭据与 IDEA 配置（已有配置默认保留）
.\scripts\v3\New-V3Env.ps1

# 生成固定种子的独立合成样本
node scripts/v3/generate-synthetic.mjs --out work/v3/synthetic

# 准备锁定版本的 OCR 语言模型
.\scripts\v3\Prepare-V3OcrAssets.ps1

# 构建并启动 V3，先迁移、再授权、最后启动运行服务
docker compose -f compose.v3.yml --env-file work/v3/compose.env up -d --build

# 验证服务健康、迁移及运行账号权限
.\scripts\v3\Verify-V3Compose.ps1
```

访问 [V3 登录页](http://127.0.0.1:18099/login)，注册普通账号。可先使用合成数据体验合同发布、仓库及账单导入、运费复算、差额建案、人工审批和到账核销。完整样本及流程见 [V3 交付手册](docs/v3/delivery/README.md)。

| 组件 | 本机隔离默认端口 |
| --- | --- |
| Gateway | 18099 |
| PostgreSQL | 55506 |
| RabbitMQ | 56806 |
| Redis | 56406 |

Compose 仅对本机发布网关及上述基础设施端口；业务服务通过内部网络访问。密码保存在被 Git 忽略的 `work/v3/compose.env` 和 `work/v3/idea.env`，无需提交或公开。

停止服务并保留数据：

```powershell
docker compose -f compose.v3.yml --env-file work/v3/compose.env stop
```

不要在已有环境执行 `down -v` 或覆盖凭据、数据库卷。

### IDEA 与测试

IDEA 打开根 `pom.xml`，选择 JDK 21，使用已提供的 `.run/V3-*.run.xml` 配置。先完成隔离数据库迁移及账号初始化，再按 [交付手册 §5](docs/v3/delivery/README.md) 启动 Identity → Document → Audit → Dispute → Legacy Host → Gateway。避免与 Compose 中对应 JVM 同时占用本机端口。

```powershell
# 仅构建各模块可执行 JAR
.\mvnw.cmd -B -DskipTests package

# 完整离线回归（含真实 PostgreSQL Testcontainers）
.\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"
```

历史完整回归仍依赖开发机的完整 `fixtures/`；V3 合成演示已脱离该依赖。浏览器验收、迁移恢复、故障注入、并发权限反证和性能实验的前置及命令见 [交付手册](docs/v3/delivery/README.md)，仅对确认归属的隔离资源执行。

## V3 演进与验收

| 阶段 | 交付内容 | 状态 |
| --- | --- | --- |
| V3-00 | 冻结基线、契约、性能门槛和恢复口径 | PASSED |
| V3-01 | 业务端口、适配器、租户与事务边界 | PASSED |
| V3-02 | document 独立服务与候选事件交接 | PASSED |
| V3-03 | identity 独立服务与跨服务认证授权 | PASSED |
| V3-04 | audit 独立服务、复算及来源守卫迁移 | PASSED（阶段内曾记录未覆盖项，后续综合证据见最终报告） |
| V3-05 | dispute 独立服务、金额并发与单写迁移 | PASSED |
| V3-06 | 四域整体验收、交付编排、演示与性能资源对照 | PASSED |

最终 V3-06-01～06-09 均通过。以下为已归档的隔离验收结果，而非本次 README 更新重新执行的测试：

| 验收内容 | 结果 |
| --- | --- |
| 最终源码离线回归 | 323 个测试（315 执行通过、8 跳过、0 失败、0 错误） |
| Chromium 普通账号业务演示 | 11/11，6 个普通账号、双企业、两业务路径及响应式页面 |
| Compose / IDEA 等价校验 | 9/9 / 6/6（未点击 IDEA GUI） |
| 迁移、恢复及回退 | 13/13，41 对表、967 事件、原件 SHA 与金额对账 |
| 跨服务与中间件故障 | 14/14 |
| 可观测性与权限 | 10/10 |
| N/N-1 兼容与回退 | 11/11 |

### 性能对照（本地合成负载）

V3-06-C 使用预冻结性能口径对照单体与四业务服务拓扑，以下 W2 固定档为一个执行进程、三轮中位结果：

| 指标 | 单体 | 四服务 |
| --- | ---: | ---: |
| 复算执行 P50 | 1052.66 ms | 661 ms |
| 端到端 P95 | 4016.26 ms | 2707 ms |
| 任务吞吐 | 0.3204 run/s | 0.41355 run/s |
| 完整且唯一执行 | 90/90 | 90/90 |

另在独立 10 万票实验中两种拓扑均 3/3 完成、行数及唯一性正确；W3 纯规则计算吞吐为 161,175 rows/s，金额不变量错误为 0。纯规则吞吐不包含数据库、消息或 HTTP，不等同于接口 QPS。两拓扑冻结验收均通过，但资源占用与扩容非线性仍需权衡。详见 [性能资源报告](docs/v3/evidence/V3-06-C-report.md) 和 [最终报告](docs/v3/evidence/V3-06-D-report.md)。

## 已知限制与后续事项

- 10 万票四服务导入确认约 24 分钟，网关默认响应超时 15 秒；大批同步提交的异步化/容量设计仍待决策。
- 1/2/4 复算执行进程不具备线性扩容，独立 JVM 和连接池增加资源成本；单数据库实例、单 broker 不代表 HA 或生产承载能力。
- 未进行生产停写切换，也未退役宿主旧表和旧本地写路径；真实远端发布、用户实例升级不属于此次隔离验收结论。
- 模型 LIVE 准确率和实际成本、真实承运商送达与追回、IDEA 图形界面点击未验证；AUTH/FIN 剩余产品口径仍待决策。
- V3-06-B 的部分证据来自此前实现提交，后续性能配置与索引变更的影响评估记录在最终报告 §1.1，并未将历史结果伪称为全量重跑。
- 历史 R4 含库 10 万票单批 ≤60 秒目标未达（113.8 秒）；OCR 冻结留出整份全字段仅 12/15，通过 V3 不能抹去历史失败。
- 所有演示为合成数据，无真实退款或客户收益证明；仓库公开再分发许可仍需确认。

## 项目目录与文档

```text
pom.xml                  Maven 聚合构建
services/
  identity-service/      身份与组织
  document-service/      文档与证据
  audit-service/         运费核验
  dispute-service/       争议追偿
  gateway/               统一访问入口
legacy-host/             过渡页面宿主与历史兼容
compose.v3.yml           V3 隔离运行编排
Dockerfile.v3            V3 镜像构建
deploy/v3/               迁移与运行账号配置
scripts/v3/              合成数据、交付验证及性能工具
docs/v3/                 V3 约束、契约、证据和交接
docs/architecture/       持久层迁移（MyBatis）等架构文档
docs/v2_plan/            历史 V2 技术演进记录
```

- [V3 总入口](docs/v3/README.md) · [执行台账](docs/v3/ledger.md) · [最终报告](docs/v3/evidence/V3-06-D-report.md) · [交接](docs/v3/handoff/V3-06.md)
- [持久层迁移入口](docs/architecture/mybatis-migration/README.md) · [迁移台账](docs/architecture/mybatis-migration/ledger.md) · [决策清单](docs/architecture/mybatis-migration/decisions.md)
- [架构设计](docs/v3/architecture.md)（规划与目标） · [服务契约](docs/v3/service-contracts.md) · [业务不变量](docs/v3/invariants.md) · [迁移与回退](docs/v3/migration.md)
- [运行与演示手册](docs/v3/delivery/README.md) · [验证规范](docs/v3/validation.md) · [性能资源报告](docs/v3/evidence/V3-06-C-report.md)
- [V2 历史入口](docs/v2_plan/START-HERE.md)：MyBatis、RabbitMQ、Redis 的引入依据、旧部署与历史证据。

历史单体的 `compose.yml`、`Start-Local.ps1`、`Stop-Local.ps1` 仍保留；8087（Docker）与 8086（本机 JVM）为历史运行实例端口，不是 V3 默认入口。旧流程不应直接用于迁移已有真实数据，V3 的运行与回退以交付手册为准。

原始运行证据在本地 `reports/v3-microservices/`，不随 Git 仓库分发；可审阅的证据摘要在 [docs/v3/evidence/](docs/v3/evidence/)。
