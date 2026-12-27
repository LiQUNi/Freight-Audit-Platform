# V3-06：新机器准备容器文档解析所需 OCR 语言资产（不依赖本机 ignored tools/）。
# 从 config/ocr-lock.json 锁定的公开 tessdata_fast 修订下载语言模型到 tools/tessdata，并校验 SHA256。
# 用法：.\scripts\v3\Prepare-V3OcrAssets.ps1
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location -LiteralPath $root
$lock = Get-Content -Raw -Encoding utf8 config/ocr-lock.json | ConvertFrom-Json
$target = Join-Path $root 'tools/tessdata'
New-Item -ItemType Directory -Path $target -Force | Out-Null
$baseUrl = "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/$($lock.tessdata.revision)"
foreach ($language in $lock.tessdata.languages) {
  $relative = "tools/tessdata/$language.traineddata"
  $expected = ($lock.files | Where-Object { $_.path -eq $relative }).sha256
  if (-not $expected) { throw "ocr-lock 缺少 $relative 摘要" }
  $path = Join-Path $root $relative
  $valid = (Test-Path -LiteralPath $path) -and ((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -eq $expected)
  if (-not $valid) {
    Invoke-WebRequest -Uri "$baseUrl/$language.traineddata" -OutFile $path
    if ((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ne $expected) { throw "tessdata 摘要不符：$relative" }
  }
}
Write-Host 'OCR tessdata 资产已就绪（摘要与 config/ocr-lock.json 一致）。'
