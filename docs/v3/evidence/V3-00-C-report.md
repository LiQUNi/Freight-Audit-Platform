# V3-00-C 报告：隔离构建、真实回归、浏览器与性能基线

执行：2026-12-26 14:04～15:20（Asia/Shanghai）。原始证据 `reports/v3-microservices/V3-00/C/20261226T060401Z/`。base `493b9b6`（`main`），被测源树=当前 HEAD 未改业务源码；构建产物 JAR SHA-256 `17B9ADACA6190E397443A47CB7F5B44CBCC190A258F32504EA50E2AD9112276B`（`target/freight-audit-platform-1.0.0.jar`，同 SHA 复制为 `target/java-freight-audit-1.0.0.jar`）。

本批承担 V3-00-04（同源完整离线回归 + 普通账号浏览器 + 真实 runtime 隔离）与 V3-00-05（可复现种子、3 轮基线、profile 冻结），并补齐 B 批静态清单的动态部分（00-02/00-03 的实测名额）。**00-05 只在本批冻结基线，未做实现前“必须达到”的门槛判定**（该判定在后续阶段按本 profile 执行）。

## 1. 隔离资源与偏差

| 项目 | 实际值 | 说明 |
|---|---|---|
| 应用 | `127.0.0.1:8096`，JVM `-Xmx2g`，`audit.model-key=''`，`quota=local` | 8096 是 `Start-R4Preview.ps1` 默认端口；8086/8087 全程未占用 |
| 数据库 | 容器 `audit-r4-preview-pg`（`postgres:16-alpine`，label `audit.scope=r4-isolated`，`127.0.0.1:55441`，库 `audit_r4_preview`，shm 1g，**本次新建卷** `8f1eb8c4…8417`） | 与历史 preview 卷 `236928c7…9858` 完全分离 |
| runtime 角色 | `audit_r4_preview_runtime`（非 super/bypass/owner，无 public schema CREATE） | 见 §5 实测 |
| 模型/队列 | 模型关闭、`reconciliation.mode=db`、不启动 RabbitMQ/Redis | 多进程/MQ 故障不在本阶段必选（V3-04） |
| 历史容器保护 | 原停止容器 `audit-r4-preview-pg` 先改名 `audit-r4-preview-pg-s04`（仅元数据，卷/数据未动），结束后保持该名 | 未启动、未删除、未写入 |

偏差与处理（失败原样保留，未降验收）：

1. **首次构建 Docker 不可用**：`verify-attempt1-docker-not-found.log`——53 个容器类测试全部 `Could not find a valid Docker environment`。原因：Docker Desktop 在 14:05 前后退出，`\\.\pipe\dockerDesktopLinuxEngine` 消失。
2. **第二次仍失败**（`verify-attempt2-docker-down.log`）：重启 Docker Desktop 后管道恢复，但 Testcontainers 2.0.5 的 `DockerClientProviderStrategy.test()` 用 `Files.exists("//./pipe/…")` 判断 socket，本机对命名管道返回 false（.NET `File.Exists` 同样 false，而 `NamedPipeClientStream.Connect` 成功、`docker.exe` 正常）。推断为环境/ACL 差异，非项目缺陷。
3. **绕行方案（不改仓库脚本、不改用户 Docker 配置）**：验收机本地起 `127.0.0.1:2375` TCP→npipe 单向转发（`work/v3-microservices/C/docker-relay.ps1`，源码见附录），仅本批测试期存活；构建以 `DOCKER_HOST=tcp://127.0.0.1:2375` 运行。Testcontainers 探针随后通过（server 29.8.2、Ryuk 0.14.0 正常）。
4. **预览进程脱离**：`Start-Process` 子进程会随 Agent 命令结束被回收，故 8096 预览由 WMI 脱离启动（`work/v3-microservices/C/launch-preview.ps1`），`state.json` 的 `pid/sha256/port` 与真实监听进程、JAR 一致。
5. **端口口径修正**：先用 8097/55446 建环境时 11/12 套件通过；`accept-r4-run-recovery.mjs` 内部固定用 `Start-R4Preview.ps1 -Reuse` 默认端口重启，8097/55446 不满足其重启断言。为同源同环境，改为脚本默认 8096/55441 重建**新卷**并重跑全部 12 组；8097/55446 的中间产物保留在 `reports/r4/R4-04-01/17982674…179826768…`，不计入验收。

## 2. 完整离线回归（00-04）

| 命令 | exit | 分母 | 证据 |
|---|---|---|---|
| `.\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"`（`DOCKER_HOST=tcp://127.0.0.1:2375`） | 0 | **162 tests / 0 failures / 0 errors / 8 skipped**，BUILD SUCCESS | `test-results/verify.log`、`test-results/surefire/`（48 个 TEST-*.xml） |

跳过 8 项均为此前既有门控：`LiveModelTest`、`LiveDocumentFlowTest`、`LiveHoldoutTest`、`HoldoutDocumentEvalTest`（LIVE/留出未授权）、`BenchmarkTest` 与 `MixedPersistencePerformanceTest`（性能开关，其中 BenchmarkTest 本批单独执行）、`ApplicationFlowTest` 1 项、`ReconciliationRunTest` 1 项（条件门控）。**跳过不记为通过**。

与历史 S04 分母一致（162/0/0/8），但本次是当前 HEAD 的同源构建，不复用旧证据。

## 3. 普通账号浏览器（00-02/00-04）

`AUDIT_TASK=R4-04-01`，Chromium（Playwright，1366×900 与 390×844），合成账号/CSV/PDF，输出先落 `reports/r4/R4-04-01/<ts>/` 再复制到 `browser/<suite>/`。

| 套件 | exit | 覆盖 |
|---|---|---|
| accept-r4-relations-workflow | 0 | 关系导入→预览→确认→复算→补收/冲销 |
| accept-r4-contract-workflow | 0 | 合同上传→送审→退回→复核→发布 |
| accept-r4-documents-workflow | 0 | 文档任务/DOCX 候选与下载 |
| accept-r4-xlsx-attachment | 0 | XLSX 费率附件行/映射 |
| accept-r4-adjustments-workflow | 0 | 补收/冲销、重复收费复核、只读用户、1366/390 |
| accept-r4-cases-workflow | 0 | 建案→送审→复核→回款→冲正→结案 |
| accept-r4-images-workflow | 0 | 图片合同/账单候选 |
| accept-r4-statement-bill | 0 | 账单表映射确认 |
| accept-r4-security-matrix | 0 | 角色/越权/CSRF 拒绝矩阵 |
| accept-r4-page-overflow | 0 | 1366/390 溢出扫描 |
| accept-r4-alerts | 0 | 告警状态机 |
| accept-r4-run-recovery | 0 | 1200 票分块→进程重启→`INTERRUPTED`→续算→原子重发布→取消不重发布（`input=8681ea0c…`，`published=b1eb28eb…`，`interrupted=f5131894…`，390 溢出 0） |

12/12 exit 0，`browser/suites.json` 记录每条命令的起止 UTC 与产物目录；失败/中断的中间目录未删除、未计通过。

## 4. 性能基线（00-05，详见 [profile](V3-00-performance-profile.md)）

| 维度 | 方案 | 结果 | 证据 |
|---|---|---|---|
| 在线混合 | `benchmark-s04-mixed.mjs`：8 worker×15 ops×3 轮=360 样本，120 ops/轮固定分布，warmup 16，nearest-rank 分位 | 0 错误；p50 44.5ms / p95 2329ms / p99 3173ms；吞吐 17.55/16.87/14.69 ops/s；recalc e2e p50 2081 / p95 3481 / p99 3667ms；取消 30/30 终态 | `performance/mixed-benchmark.json` |
| 1200 票复算（db 调度） | `benchmark-s02-db.mjs`（`AUDIT_TASK=S02-B`）：3 轮×5 次=15 个完整运行 | 提交 p50 447.2～1498.6ms；排队 p50 848.9～1795.6ms；执行 p50 724.4～2393.6ms；端到端 p50 2524～5641ms、p95 2537～8718ms；完成吞吐 0.171/0.395/0.329 run/s | `performance/s02-db/benchmark.json` |
| 规则吞吐（进程内） | `BenchmarkTest`（`-Daudit.performance=true`）：1000/10000/100000 票各 3 次 | 中位 58 222 / 94 256 / 150 610 rows/s；金额不变量错误 0 | `performance/rules.json`、`performance/rules-benchmark.log`（exit 0） |

口径分离：submit=HTTP 受理；queue=受理到执行占用；execute=占用到发布提交；end-to-end=受理到观测终态。`queue` 含事务准备，非纯提交后等待。十万票只做了进程内规则，**未做**十万票 DB 复算；本轮不宣称生产容量。

## 5. 真实 runtime 的数据库事实（00-03 动态补齐）

fresh 库 `audit_r4_preview`（PG 16.16，`public` 单 schema，Flyway 49 条、untracked=9）：

| 事实 | 实测 |
|---|---|
| 表 / 视图 / 函数 | 58 / 1（`recovery_balance`）/ 46 |
| 触发器 | 70 个实例、40 个不同名（DO 循环按源表展开） |
| 外键 | 79 |
| RLS 策略 | 56 条，覆盖 43 张 `tenant_*` 表 + 身份/告警表专用策略（`app_user`、`organization`、`membership`、`invitation`、`audit_alert` 等按动作拆分） |
| RLS 启用/强制 | 48 / 43 |
| runtime 角色 | `super=false bypassrls=false createdb=false createrole=false login=true`；拥有 0 张表；`public` 无 CREATE |
| runtime 授权 | SELECT 53、INSERT 52、UPDATE 52、DELETE 52 张表；序列 4、函数 26 |
| 未受 RLS 保护的运行角色写表 | `app_user`、`audit_alert`、`batch_job_*`(6)、`invitation`、`membership`、`organization` |
| 迁移 | `flyway_schema_history` 49 行，最新版本 49（列 `version` 为文本，字符串 max 为 `9`，需按序数解释） |

与 B 批静态清单差异：静态 51 张 `create table` + Spring Batch 6 张 + `flyway_schema_history` = 58；触发器 40 个名字经循环展开为 70 个实例；策略 33 条静态 `create policy` 经 `DO` 循环展开为 56 条。差异已解释，不视为缺口。未受 RLS 写的表属身份/告警/框架表，与 B 批“按设计例外”一致，拆库时须由 AUTH 协议替代（AUTH OPEN）。

## 6. 状态、缺口与未验

- V3-00-04：**通过**（同源 162/0/0/8 + 12/12 浏览器 + 真实 PG/runtime 隔离）。
- V3-00-05：**基线已冻结**；相对 [validation §3](../validation.md) 的更严要求存在以下缺口，如实保留、不改阈值：
  1. 1200 票复算为 15 个完整运行（要求每拓扑 ≥30）；
  2. 在线混合每轮 120 操作（要求每轮 ≥1000），本轮共 360 样本；
  3. 未做 1/2/4 worker 对比实验（当前单体单队列，worker 并发不可独立配置）；
  4. 未做十万票/十万收费的 DB 复算（仅进程内规则）；
  5. 文档隔离矩阵（OCR 繁忙/模型超时/worker 退出）按计划属 V3-04；
  6. DB 容器无 CPU/内存限额，宿主机 16 vCPU/15.3 GiB 与其他进程共享，未做固定 CPU 预算的扩容实验；
  7. 未做真实模型、真实外发、LIVE 留出。
- 历史未达保留：R4-06-04 ≤60 秒未达、OCR 三份历史失败、LIVE/GUI 限制继续保留，本批未改变其结论。

## 7. 命令与环境定位

```
DOCKER_HOST=tcp://127.0.0.1:2375 .\mvnw.cmd -B clean verify "-Daudit.testcontainers=true"
pwsh scripts/Start-R4Preview.ps1 -Port 8096 -DatabasePort 55441 -ReconciliationMode db   # 首次建库（-Reuse 复用）
AUDIT_TASK=R4-04-01 node scripts/<12 个 accept-r4-*.mjs>
S04_BASE=http://127.0.0.1:8096 S04_OUT=reports/v3-microservices/V3-00/C/20261226T060401Z node scripts/benchmark-s04-mixed.mjs
AUDIT_TASK=S02-B node scripts/benchmark-s02-db.mjs
.\mvnw.cmd -B test -Dtest=BenchmarkTest -Daudit.performance=true -Daudit.testcontainers=false
```

## 附录：TCP→npipe 转发（仅验收机环境适配，未提交仓库）

```powershell
# 监听 127.0.0.1:2375，逐连接把 TCP 双向字节转发到 \\.\pipe\dockerDesktopLinuxEngine
$source=@'
using System;using System.IO.Pipes;using System.Net;using System.Net.Sockets;using System.Threading.Tasks;
public static class DockerPipeRelay{
 public static void Start(int port,string pipeName){
  var listener=new TcpListener(IPAddress.Loopback,port);listener.Start();
  Task.Run(async()=>{while(true){var client=await listener.AcceptTcpClientAsync();
#pragma warning disable 4014
   Task.Run(()=>Handle(client,pipeName));
#pragma warning restore 4014
  }});
 }
 static async Task Handle(TcpClient client,string pipeName){
  using(client)using(var pipe=new NamedPipeClientStream(".",pipeName,PipeDirection.InOut,PipeOptions.Asynchronous)){
   try{await pipe.ConnectAsync(5000);var net=client.GetStream();
    var up=pipe.CopyToAsync(net);var down=net.CopyToAsync(pipe);await Task.WhenAny(up,down);
   }catch{}
  }
 }
}
'@
Add-Type -TypeDefinition $source -Language CSharp; [DockerPipeRelay]::Start(2375,'dockerDesktopLinuxEngine')
```
