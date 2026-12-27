# V3-06：验证 .run/V3-*.run.xml 的 IDEA 运行配置（与 GUI 按钮分开记录）。
# 校验项：XML 可解析；MAIN_CLASS_NAME 与 JAR MANIFEST Start-Class 一致；模块 artifactId 存在；
#         以 .run 中的 PROGRAM_PARAMETERS 启动 JVM（不注入 idea.env 对应环境变量，证明由 spring.config.import 提供配置）；
#         等待健康端点返回 UP 后停止进程。
param(
  [string]$OutFile = '',
  [int]$HealthTimeoutSeconds = 120
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$ideaEnvPath = Join-Path $root 'work/v3/idea.env'
if (-not (Test-Path $ideaEnvPath)) { throw '缺少 work/v3/idea.env：先运行 scripts/v3/New-V3Env.ps1' }
if (-not $OutFile) { $OutFile = Join-Path $root 'work/v3/idea-verify.json' }
$envKeys = @()
foreach ($line in Get-Content $ideaEnvPath) {
  if ($line -match '^\s*([A-Z0-9_]+)=') { $envKeys += $Matches[1] }
}
$moduleJar = @{
  'identity-service' = 'services/identity-service/target/identity-service-1.0.0.jar'
  'document-service' = 'services/document-service/target/document-service-1.0.0.jar'
  'audit-service' = 'services/audit-service/target/audit-service-1.0.0.jar'
  'dispute-service' = 'services/dispute-service/target/dispute-service-1.0.0.jar'
  'gateway' = 'services/gateway/target/gateway-1.0.0.jar'
  'legacy-host' = 'legacy-host/target/legacy-host-1.0.0.jar'
}
$configs = Get-ChildItem (Join-Path $root '.run') -Filter 'V3 *.run.xml' | Sort-Object Name
$order = @('V3 Identity Service', 'V3 Document Service', 'V3 Audit Service', 'V3 Dispute Service', 'V3 Legacy Host', 'V3 Gateway')
$results = @()
$procs = @()
$logDir = Join-Path $root 'work/v3/idea-logs'
New-Item -ItemType Directory -Path $logDir -Force | Out-Null
function Wait-Health([string]$url, [int]$timeout, [System.Diagnostics.Process]$proc, [string]$logFile) {
  $started = Get-Date
  while (((Get-Date) - $started).TotalSeconds -lt $timeout) {
    if ($proc.HasExited) { return @{ ok = $false; status = "exited:$($proc.ExitCode)"; seconds = [math]::Round(((Get-Date) - $started).TotalSeconds, 1); body = (Get-Content $logFile -Tail 6 -ErrorAction SilentlyContinue) -join ' | ' } }
    try {
      $response = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 3
      $body = if ($response.Content -is [byte[]]) { [Text.Encoding]::UTF8.GetString($response.Content) } else { [string]$response.Content }
      if ($response.StatusCode -eq 200 -and ($body -notmatch '"status"\s*:\s*"DOWN"') -and ($body -notmatch '"up"\s*:\s*false')) {
        return @{ ok = $true; status = "$($response.StatusCode)"; seconds = [math]::Round(((Get-Date) - $started).TotalSeconds, 1); body = $body.Substring(0, [Math]::Min(180, $body.Length)) }
      }
    } catch { }
    Start-Sleep -Milliseconds 500
  }
  return @{ ok = $false; status = 'timeout'; seconds = $timeout; body = (Get-Content $logFile -Tail 6 -ErrorAction SilentlyContinue) -join ' | ' }
}
try {
  foreach ($name in $order) {
    $file = Join-Path $root ".run/$name.run.xml"
    if (-not (Test-Path $file)) { throw "缺少 .run 配置：$name" }
    [xml]$xml = Get-Content $file -Raw
    $cfg = $xml.component.configuration
    $module = $cfg.module.name
    $mainClass = ($cfg.option | Where-Object { $_.name -eq 'MAIN_CLASS_NAME' }).value
    $params = ($cfg.option | Where-Object { $_.name -eq 'PROGRAM_PARAMETERS' }).value
    $jarRel = $moduleJar[$module]
    $entry = [ordered]@{ config = $name; module = $module; mainClass = $mainClass; jar = $jarRel; programParameters = $params; pass = $false }
    if (-not $jarRel) { $entry.error = '未知模块'; $results += $entry; continue }
    $jar = Join-Path $root $jarRel
    if (-not (Test-Path $jar)) { $entry.error = '缺少 JAR（先构建）'; $results += $entry; continue }
    $zip = [System.IO.Compression.ZipFile]::OpenRead($jar)
    $mf = $zip.GetEntry('META-INF/MANIFEST.MF')
    $reader = New-Object System.IO.StreamReader($mf.Open())
    $manifest = $reader.ReadToEnd(); $reader.Close(); $zip.Dispose()
    # MANIFEST.MF 每行超过 72 字节会折行（续行以单个空格开头），先展开再比对。
    $manifest = $manifest -replace "`r?`n ", ''
    if ($manifest -notmatch "Start-Class:\s*$([regex]::Escape($mainClass))") { $entry.error = 'MAIN_CLASS_NAME 与 JAR Start-Class 不一致'; $results += $entry; continue }
    if (-not ($params -match [regex]::Escape("--spring.config.import=optional:file:work/v3/idea.env[.properties]"))) { $entry.error = 'PROGRAM_PARAMETERS 缺少 idea.env 导入'; $results += $entry; continue }
    $portMatch = [regex]::Match($params, '--server\.port=(\d+)')
    if (-not $portMatch.Success) { $entry.error = 'PROGRAM_PARAMETERS 缺少 --server.port'; $results += $entry; continue }
    $port = [int]$portMatch.Groups[1].Value
    $healthUrl = if ($module -eq 'gateway') { "http://127.0.0.1:$port/health" } else { "http://127.0.0.1:$port/actuator/health" }
    $argList = @('-jar', $jar) + ($params -split '\s+')
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = 'java'
    foreach ($arg in $argList) { $psi.ArgumentList.Add($arg) }
    $psi.WorkingDirectory = $root
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    # 清除与 idea.env 同名的继承环境变量，证明配置来自 spring.config.import 文件而非外部 env。
    foreach ($key in $envKeys) { if ($psi.Environment.ContainsKey($key)) { [void]$psi.Environment.Remove($key) } }
    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    $logFile = Join-Path $logDir "$module.out.log"
    $errFile = Join-Path $logDir "$module.err.log"
    [void]$proc.Start()
    $outTask = $proc.StandardOutput.ReadToEndAsync()
    $errTask = $proc.StandardError.ReadToEndAsync()
    $procs += @{ proc = $proc; out = $outTask; err = $errTask; outFile = $logFile; errFile = $errFile }
    $health = Wait-Health $healthUrl $HealthTimeoutSeconds $proc $logFile
    $entry.healthUrl = $healthUrl
    $entry.healthStatus = $health.status
    $entry.healthSeconds = $health.seconds
    $entry.healthBody = $health.body
    $entry.pass = [bool]$health.ok
    $results += $entry
    if (-not $health.ok) { break }
  }
} finally {
  foreach ($item in $procs) {
    try { if (-not $item.proc.HasExited) { $item.proc.Kill($true) } } catch { }
    try { $item.proc.WaitForExit(5000) | Out-Null } catch { }
    try { Set-Content -LiteralPath $item.outFile -Value $item.out.GetAwaiter().GetResult() -Encoding utf8 } catch { }
    try { Set-Content -LiteralPath $item.errFile -Value $item.err.GetAwaiter().GetResult() -Encoding utf8 } catch { }
  }
}
$all = ($results.Count -eq $order.Count) -and (($results | Where-Object { -not $_.pass }).Count -eq 0)
$summary = [ordered]@{ ok = $all; note = 'IDEA GUI 按钮点击未在本环境执行；以同参数 JVM 启动与 MANIFEST/模块校验为证据'; results = $results }
$json = $summary | ConvertTo-Json -Depth 6
Set-Content -LiteralPath $OutFile -Value $json -Encoding utf8NoBOM
Write-Host ("IDEA_CONFIG_VERIFY ok=$all configs=$($results.Count) failed=$(($results | Where-Object { -not $_.pass }).Count) out=$OutFile")
if (-not $all) { exit 1 }
