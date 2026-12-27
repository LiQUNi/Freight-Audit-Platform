# V3-06-01：锁定源码/构建/契约/迁移/依赖版本与构建产物摘要（不修改任何文件）。
param([string]$OutFile = 'work/v3/version-lock.json')
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root
function Sha256File([string]$path) {
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try {
    $stream = [System.IO.File]::OpenRead((Resolve-Path $path))
    try { return ([Convert]::ToHexString($sha.ComputeHash($stream))).ToLowerInvariant() } finally { $stream.Dispose() }
  } finally { $sha.Dispose() }
}
function Sha256Text([string]$text) {
  $sha = [System.Security.Cryptography.SHA256]::Create()
  try { return ([Convert]::ToHexString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($text)))).ToLowerInvariant() } finally { $sha.Dispose() }
}
$gitStatus = @(git status --short)
$lock = [ordered]@{ generatedAt = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ') }
$lock.git = [ordered]@{
  branch = (git branch --show-current).Trim()
  head = (git rev-parse HEAD).Trim()
  headShort = (git rev-parse --short HEAD).Trim()
  headDate = (git show -s --format=%cI HEAD).Trim()
  clean = ($gitStatus.Count -eq 0)
  changedFiles = $gitStatus
}
$lock.runtime = [ordered]@{
  java = ((& java -version 2>&1) | Select-Object -First 1).ToString().Trim()
  mavenWrapper = (Get-Content .mvn/wrapper/maven-wrapper.properties | Where-Object { $_ -match '^distributionUrl=' })
  node = (& node --version).Trim()
  dockerCompose = ((& docker compose version) -join ' ').Trim()
}
[xml]$pom = Get-Content pom.xml -Raw
$props = [ordered]@{}
foreach ($node in $pom.project.properties.ChildNodes) { if ($node.Name -and $node.InnerText) { $props[$node.Name] = $node.InnerText.Trim() } }
$lock.build = [ordered]@{
  groupId = $pom.project.groupId; artifactId = $pom.project.artifactId; version = $pom.project.version
  modules = @($pom.project.modules.module)
  properties = $props
}
$lock.migrations = [ordered]@{}
foreach ($dir in @('legacy-host/src/main/resources/db/migration', 'services/identity-service/src/main/resources/db/migration', 'services/document-service/src/main/resources/db/migration', 'services/audit-service/src/main/resources/db/migration', 'services/dispute-service/src/main/resources/db/migration')) {
  $files = @(Get-ChildItem $dir -Filter '*.sql' -ErrorAction SilentlyContinue | Sort-Object Name)
  $entries = @($files | ForEach-Object { [ordered]@{ file = $_.Name; sha256 = (Sha256File $_.FullName) } })
  $combined = ($entries | ForEach-Object { "$($_.file):$($_.sha256)" }) -join "`n"
  $lock.migrations[$dir] = [ordered]@{ count = $files.Count; combinedSha256 = (Sha256Text $combined); files = $entries }
}
$lock.contracts = [ordered]@{}
foreach ($file in (Get-ChildItem docs/v3/contracts -Filter '*.md' | Sort-Object Name)) {
  $lock.contracts[$file.Name] = Sha256File $file.FullName
}
$lock.artifacts = [ordered]@{}
foreach ($jar in @('legacy-host/target/legacy-host-1.0.0.jar', 'services/identity-service/target/identity-service-1.0.0.jar', 'services/document-service/target/document-service-1.0.0.jar', 'services/audit-service/target/audit-service-1.0.0.jar', 'services/dispute-service/target/dispute-service-1.0.0.jar', 'services/gateway/target/gateway-1.0.0.jar')) {
  if (Test-Path $jar) {
    $item = Get-Item $jar
    $lock.artifacts[$jar] = [ordered]@{ bytes = $item.Length; sha256 = (Sha256File $jar); modifiedUtc = $item.LastWriteTimeUtc.ToString('yyyy-MM-ddTHH:mm:ssZ') }
  } else { $lock.artifacts[$jar] = @{ missing = $true } }
}
$tracked = @(git ls-files)
$lines = foreach ($path in $tracked) { if (Test-Path -LiteralPath $path -PathType Leaf) { "$path $((Sha256File $path))" } }
$lock.sourceTree = [ordered]@{ trackedFiles = $tracked.Count; contentSha256 = (Sha256Text (($lines | Sort-Object) -join "`n")) }
$lock | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $OutFile -Encoding utf8NoBOM
Write-Host ("VERSION_LOCK out=$OutFile head=$($lock.git.headShort) clean=$($lock.git.clean) tracked=$($tracked.Count) sourceSha=$($lock.sourceTree.contentSha256)")
