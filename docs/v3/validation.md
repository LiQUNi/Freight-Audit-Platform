# V3 验证、证据与 Git 门禁

## 1. 区分规划与实施

本次只写Markdown，执行文档链接/编号/范围/事实与Git diff检查，不运行Maven、浏览器、Docker或数据迁移。文档检查通过仅表示DOCS_READY，不表示V3-00或任何业务验收通过。

后续实施按 AGENTS：授权→工作卡→基线/失败反例→最小实现→定向验证→批次验收→阶段出口→报告/台账→READY_TO_COMMIT→本地提交/核实SHA→交接。小批次至少完成对应断言和受影响回归；阶段出口必须同源完整离线回归、相关普通账号浏览器、所需真实集成/故障/迁移，不能每批只compile。

plan中一个spec ID可以先经过设计、实现、故障验证多个批次。工作卡须写明本批承担的子断言；“设计交付通过”不等于该完整spec ID已PASS，只有全部行为和运行证据满足后才能在阶段报告标PASS。阶段出口核对全部必选ID，不因早期批次已提交而跳过后续验证。

## 2. 测试层级与门槛

| 层级 | 要验证的事实 | 不能替代 |
|---|---|---|
| 确定性规则/状态测试 | 单位/金额/日期/资格/状态迁移 | 真实持久化与并发 |
| 契约测试 | API/schema/错误/幂等、N/N-1组合、消费者兼容 | 实际多进程断网/重启 |
| 真PG runtime集成 | RLS/非owner/FK/事务/锁/唯一性/迁移/审计 | H2或管理员连接/mock |
| 真MQ/Redis | 持久意图/confirm/return/ack/重复/丢响应、共享配额故障关闭 | 仅mock broker/client |
| 多进程服务测试 | 身份/资金/租约竞态、跨服务恢复、实际DB结果 | 同JVM直接调用或只检查HTTP200 |
| 普通账号浏览器 | 注册/切企业/上传/审核/复算/建案/回款、中文失败提示、1366/390 | 管理员专用入口、静态截图 |
| 迁移和恢复 | 新旧库/原件/版本/关联对账、单写者、切换后新数据的恢复 | 只验证FreshDB或旧备份可读 |

逐项检查tests/failures/errors/skipped与总分母，关键断言跳过不算通过。外部模型可用确定性fake并捕获实际调用，明确只证明编排/额度/失败处理；付费LIVE另行授权且独立报告。环境缺失、关键样本缺失、安全资金失败均不能标PASS。

离线构建使用当前项目Maven Wrapper，例如既有 `.\mvnw.cmd -B clean verify '-Daudit.testcontainers=true'`；多模块后按实际构建更新命令并留原始exit code。本句是未来命令参考，本次没有执行。旧脚本先审查实际目标、凭据来源、输出路径和模型关闭设置。

## 3. 性能与资源实验

V3-00在实现前冻结benchmark profile：机器/版本、CPU/RAM/容器限额、数据/seed、SQL/索引、连接池、并发、请求比例、预热/采样数量/分位算法、3轮条件、阈值及业务错误容许范围。不能在新方案跑完后修改阈值或只保留最好一轮。

必测维度：

- 单体基线与当前过渡/最终拓扑，同数据/功能/环境比较；固定总CPU/内存/连接预算与增加资源的扩容实验分开，不能把加机器收益全归因于拆服务。
- 核验worker 1/2/4；分别记录submit、queue、execute、end-to-end，吞吐、取消耗时、旧发布可见性。常规固定1200票输入每拓扑每轮至少30个完整运行；大样本保持十万票/十万收费，每拓扑至少3次完整运行，逐次报告，不用3个值宣称可靠P99。数据规模如因环境不足做不到记BLOCKED/未验，不改称等价。
- 在线查询/写入混合多租户：每拓扑至少3轮，每轮至少1000个操作，预热不计样本；请求比例在00冻结，保留角色/相同源锁冲突与独立输入两组，预期409另列业务冲突率，不隐藏在成功率中。
- 文档隔离：正常/受限OCR繁忙/模型超时/worker退出，比较不依赖文档的查询/人工核验/核销P95/P99、错误、CPU/RSS/GC/连接、DB锁；不用缩减解析预算或mock全部解析证明隔离。

正确性硬门：0跨租户、0超额/重复有效金额、0半批发布；预期拒绝与注入错误单列。性能门槛由00同环境3轮后、实现前设定数值并记录依据，至少包括正常混合查询延迟退化上限、document故障下独立路径错误/延迟边界、任务处理吞吐/端到端目标及资源预算。未冻结profile不得开展后继改造；不预先承诺提速。若不达，记录实际原因并在授权范围修复或经明确范围决策处理，不能事后将未达降成“仅报告即可PASS”。历史≤60s未达独立保留。

## 4. 故障矩阵最低覆盖

每场景记录目标进程/库/队列归属、注入动作、预期状态、恢复动作、真实DB/事件水位与不变量。

1. 本地commit后未发、confirm后未记、消费提交后未ack、HTTP成功后响应丢失。
2. 文档重复上传/候选重复交付/取消完成竞争、多worker恢复时旧执行者、解析预算耗尽与人工回退。
3. 身份撤权/禁用/角色变化与在途提交/发布竞争、错误受众/篡改上下文、identity失联/恢复。
4. 复算块内/块后kill、租约失效旧token、取消发布竞争、输入/实现摘要变化、broker/DB暂停恢复。
5. 两案争同收费、来源调整与建案/送审竞争、超时重试、协调者退出/许可到期、注册占用不误释放。
6. 回款重复/并发超额、冲正重复及结案竞争、LEGACY后续核销。
7. Redis失联/策略错误/重启/数据丢失，shared故障不退local；模型调用次数和控制标记一致。

## 5. 证据与可复现交付

运行输出：`reports/v3-microservices/<phase>/<batch>/<UTC>/`。至少保存summary.md、commands及exit codes、test-results、api、db、browser、faults、performance、artifacts.sha256。源码以base HEAD+实际源树/差异hash和产物hash标识；命令、截图/HTTP/DB属于同一构建。

reports/、fixtures/、work/当前被忽略。实际运行原始证据留本地并在ledger记录存在性/hash；另在 `docs/v3/evidence/` 提交脱敏小摘要、断言结果、复现命令及本地原始证据索引，必要时保存可公开的紧凑JSON/表格。不可提交真实单据/备份/密钥/巨量日志，不能只给ignored链接让新机器无从复现。独立合成生成说明/允许的生成器需随开发提交，冻结历史夹具不改。

Git检查：暂存明确文件→staged diff/--check/--stat→敏感信息/无关变更核查→验证测试源码一致→提交→核实实际SHA。实现提交可由下一纯文档提交补录SHA；不自引用循环、不amend。完整阶段授权默认允许门禁后的本地提交；本次文档授权不自动包含commit。push/merge/tag/release/用户实例部署逐次另行授权。

## 6. 状态定义

实施批次：NOT_STARTED → IN_PROGRESS → READY_TO_COMMIT → PASSED；受阻标BLOCKED，修复后回原批次，不改名。READY_TO_COMMIT表示所有该批强制验收和证据已满足且获本地提交授权；PASSED另需实际提交核实。一次只有一个实施批次IN_PROGRESS。

纯规划文档状态单独使用DRAFT/DOCS_READY，不计阶段PASS。NOT_NEEDED/REJECTED仅可用于经ADR规定的可选技术实验，不能跳过四个必选服务或关键断言。用户暂停、关键环境不可用、未定产品决策不等于完成。非关键外部LIVE/GUI是否影响最终交付按spec明确处理，不隐藏跳过。

## 7. 文档检查

本轮检查：相对链接实际存在、阶段ID和plan小批次与ledger/test-matrix一致、所有spec断言唯一、引用的断言存在、没有将提案/历史报告记为新PASS、工作区仅Markdown、旧文档/源码无改动。机器检查之外人工复核AUTH/FIN硬门、迁移后新写入回退、Git/skills冲突与授权一致。

以下是**本次规划交付**的可复现只读检查，在仓库根PowerShell执行；其中“tracked diff为空、暂存区为空”只适用本次新增文档快照，不是未来实施状态要求。脚本不运行应用、不写文件。

```powershell
$ErrorActionPreference = 'Stop'
$files = @(Get-Item AGENTS.md) + @(Get-ChildItem docs/v3 -Recurse -File -Filter '*.md')
$issues = [System.Collections.Generic.List[string]]::new()
$ids = @{}
$batchCount = 0
foreach ($file in $files) {
  $body = [IO.File]::ReadAllText($file.FullName)
  if (-not $body.EndsWith([string][char]10) -or $body -match '(?m)[ \t]+$') { $issues.Add("Whitespace: $($file.Name)") }
  foreach ($m in [regex]::Matches($body, '\[[^\]]+\]\((?<p>[^)]+)\)')) {
    $p = $m.Groups['p'].Value.Trim('<','>')
    if ($p -match '^(https?://|mailto:|#)') { continue }
    $p = ($p -split '#')[0]
    if (-not (Test-Path -LiteralPath (Join-Path $file.DirectoryName $p))) { $issues.Add("Link: $($file.Name) -> $p") }
  }
  if ($file.Name -eq 'spec.md') {
    foreach ($m in [regex]::Matches($body, '(?m)^\|\s*(V3-\d{2}-\d{2})\s*\|')) {
      $id = $m.Groups[1].Value
      if ($ids.ContainsKey($id)) { $issues.Add("Duplicate: $id") }
      $ids[$id] = $file.FullName
    }
  }
  if ($file.Name -eq 'plan.md') { $batchCount += [regex]::Matches($body, '(?m)^\|\s*V3-\d{2}-[A-E]\s*\|').Count }
}
$counts = @(6,8,10,9,10,10,9)
foreach ($stage in 0..6) {
  $prefix = 'V3-{0:D2}' -f $stage
  $dirs = @(Get-ChildItem docs/v3/phases -Directory | Where-Object { $_.Name.StartsWith($prefix) })
  if ($dirs.Count -ne 1) { $issues.Add("Phase: $prefix"); continue }
  foreach ($name in @('intent.md','spec.md','plan.md')) {
    if (-not (Test-Path -LiteralPath (Join-Path $dirs[0].FullName $name))) { $issues.Add("Missing: $prefix/$name") }
  }
  foreach ($n in 1..$counts[$stage]) {
    $id = '{0}-{1:D2}' -f $prefix,$n
    if (-not $ids.ContainsKey($id)) { $issues.Add("Missing: $id") }
  }
  $plan = [IO.File]::ReadAllText((Join-Path $dirs[0].FullName 'plan.md'))
  $batches = if ($stage -eq 4) { @('A','B','C','D','E') } else { @('A','B','C','D') }
  foreach ($batch in $batches) {
    if ($plan -notmatch "\|\s*$prefix-$batch\s*\|") { $issues.Add("Batch: $prefix-$batch") }
  }
}
foreach ($file in $files) {
  foreach ($m in [regex]::Matches([IO.File]::ReadAllText($file.FullName), 'V3-\d{2}-\d{2}(?!\d)')) {
    if (-not $ids.ContainsKey($m.Value)) { $issues.Add("Unknown ID: $($m.Value)") }
  }
}
$status = @(git status --porcelain --untracked-files=all)
foreach ($line in $status) {
  $p = $line.Substring(3)
  if ($p -ne 'AGENTS.md' -and $p -notmatch '^docs/v3/.+\.md$') { $issues.Add("Scope: $p") }
}
git diff --quiet
if ($LASTEXITCODE -ne 0) { $issues.Add('Unexpected tracked diff') }
git diff --cached --quiet
if ($LASTEXITCODE -ne 0) { $issues.Add('Unexpected staged content') }
git diff --check
if ($LASTEXITCODE -ne 0) { $issues.Add('git diff --check failed') }
if ($files.Count -ne 42 -or $ids.Count -ne 62 -or $batchCount -ne 29) { $issues.Add('Unexpected document/ID/batch count') }
[pscustomobject]@{files=$files.Count; assertions=$ids.Count; batches=$batchCount; issues=$issues.Count} | ConvertTo-Json -Compress
$issues
if ($issues.Count -gt 0) { throw 'V3 planning document check failed' }
```
