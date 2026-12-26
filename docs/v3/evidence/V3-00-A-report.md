# V3-00-A 报告：当前可核实清单

执行时间：2026-12-26T05:51Z 起。原始输出：`reports/v3-microservices/V3-00/A/20261226T055040Z/`（inventory.txt、migrations.txt、data-inventory.txt、dependency-tree.txt）。本报告只登记事实，不声称任何业务验收。

## 1. Git/工作区（V3-00-01）

| 项 | 实测 |
|---|---|
| 分支 / HEAD | `main` / `493b9b64a2d107c3bf500442248d9c0daff04f55`（tree `7a9e110af2ad2f2b075bc986489275e0a70f54d9`） |
| 工作区 | `git status --porcelain -uall` 空；`git diff HEAD`、`git diff --cached` 空；`git stash list` 空。无用户未提交改动需要保护 |
| 最近提交 | 493b9b6 确定v3阶段方案…；1167ad0 修改skill；1370acd 增加 MyBatis，引入部分 Redis 功能；8713001/33a210b docs(upgrade) |
| 跟踪文件 / 源码 | tracked 407；`src/main/java` 104 个 .java；`src/test/java` 54 个 .java（165 个 `@Test`，0 个 `@ParameterizedTest`）；templates 7 个文件 |
| 历史编号 | `reports/v3/`（acceptance、deepseek、M0～M6、verification）是**历史同名 V3**，本次不复用、不改名；本轮编号固定 V3-00～V3-06，证据根 `reports/v3-microservices/` |

差异说明：规划期 baseline 记录的 HEAD 是 `1167ad0`，当前 HEAD 为 `493b9b6`（仅文档/交接/模板变更）。旧 `target/` 内 JAR 时间戳 2026-12-18 20:58，早于当前 HEAD 且无证据证明与当前源树同源，按**过期产物**处理，C 批必须重建。

## 2. 构建与依赖

- Java 21.0.11（Oracle，`D:\app\JDK`）；Maven Wrapper 3.9.16；平台 Windows 11 家庭版中文版，AMD Ryzen 7 8845HS（8 核/16 线程），内存 15.3 GB；Docker Engine 29.8.2（本地缓存 `postgres:16-alpine`、`rabbitmq:4.4.2-alpine`）；Node 24.21.0 + Playwright chromium 1259（`work/browser`）。
- POM 实际声明：Spring Boot 4.1.3 父、Spring AI 2.0.3 BOM、MyBatis starter 4.1.0、Jackson 2.20.1、POI 5.5.1、PDFBox 3.0.6、OpenNLP 2.5.7、Testcontainers PostgreSQL 1.21.3；依赖树 246 行（`dependency-tree.txt`，未逐条审核许可证/漏洞）。
- 入口配置 `src/main/resources/application.properties`：默认 `DATABASE_URL=jdbc:postgresql://127.0.0.1:55435/freight_audit_java`、`DB_USER=postgres`、连接池 30、`plan_cache_mode=force_custom_plan`。默认值属用户本地运行时，不是本轮测试库。

## 3. 迁移

`src/main/resources/db/migration` 共 **49** 个文件（V1～V49），逐文件 SHA-256 见 `migrations.txt`。本轮只读，不改历史迁移。规划期记录 `tools/`、`work/`、`fixtures/`、`reports/` 被 `.gitignore` 忽略，本轮复核一致。

## 4. 样本与历史证据

| 目录 | 文件数 / 大小 | 性质 |
|---|---|---|
| `fixtures/acceptance` | 24 / 2.0 MB | 冻结文档/表格验收样本（含 8 份 holdout PDF、truth.json/manifest.json） |
| `fixtures/parcel` | 2 / 0.2 MB | 规则/复算输入 |
| `fixtures/r4` + `fixtures/realistic-20261214` + `fixtures/upstream` + `fixtures/v3` | 324/7.5 MB、8/0.2 MB、4/0.4 MB、2/0.0 MB | 历史合成/上游样本，冻结 |
| `reports/tech-upgrade/S04/20261218124837/` | 存在 | 历史 S04 报告证据（162 tests/0F/0E/8S、14 组浏览器、故障/性能/恢复） |
| `reports/v2`、`reports/r4`、`reports/v3`、`work/v3` 等 | 存在（166～1270 MB 级） | 历史证据，只读引用，不重写、不当作本轮 PASS |

历史限制原样保留：R4-06-04 十万票/十万收费含库 113.8s 对 ≤60s 未达；冻结 OCR 三份整份失败；S04 LIVE 未执行、IDEA GUI BLOCKED；单 broker 不宣称高可用。

## 5. 环境与资源归属

- 用户实例端口 8086/8087 当前**无监听**（未检查其进程是否曾启动；不据此推断在线或离线）。55435 无监听：`work/pgdata` 为本机用户运行时数据目录，`pg_ctl status` 返回“服务器未运行”，本轮不启动、不写入。
- 6379 由 PID 8532（redis-server）监听，属既有本地 Redis，本轮不使用、不修改。
- 既有容器 `audit-r4-preview-pg`（Exited）、`freight-audit-s02-mq-rabbitmq-1`（Exited）等属历史隔离资源，本轮未启动、未删除。
- 本轮已做的环境动作：启动 Docker Desktop（本机 OS 资源）以便 C 批 Testcontainers；**尚未创建任何容器/卷/数据库**。
- 未读取 `.env`、`work/*password*`、`.secrets/` 等凭据内容；本报告与证据不含密钥。

## 6. 未知与待处理

- 旧 `target/java-freight-audit-1.0.0.jar` 与当前 HEAD 的对应关系未知，C 批重建后再引用。
- 用户 8086/8087 实例是否在线未检查，后续任何测试不得使用。
- 历史 `reports/` 内 claims 未逐份重跑，不转为本轮结果。

## 7. 结论

V3-00-01 的可追溯清单已建立，未知项与过期产物已登记；未执行构建/测试/浏览器/迁移/恢复（属 B～D 批）。本批不修改业务源码、POM、配置、迁移与历史证据。
