$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$taskRoot=(Get-Location).Path
$taskLock=Get-Content -Raw -Encoding utf8 config/ocr-lock.json|ConvertFrom-Json
function Test-LockedFile($taskEntry){
    $taskPath=[IO.Path]::GetFullPath((Join-Path $taskRoot $taskEntry.path))
    if(-not $taskPath.StartsWith((Join-Path $taskRoot 'tools')+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'OCR清单路径超出tools目录'}
    if(-not(Test-Path -LiteralPath $taskPath)){return $false}
    if((Get-FileHash -LiteralPath $taskPath).Hash -ne $taskEntry.sha256){throw "OCR依赖摘要不符：$($taskEntry.path)，已停止；请核对本地改动"}
    return $true
}
$taskMissing=@($taskLock.files|Where-Object {-not(Test-LockedFile $_)})
if($taskMissing.Count -gt 0){
    New-Item -ItemType Directory -Force -Path work/r4/ocr-packages,tools/ocr,tools/ocr/licenses,tools/tessdata | Out-Null
    $taskArchive=Join-Path $taskRoot 'work/r4/ocr-packages/tesseractocr.5.5.8.zip'
    if(-not(Test-Path -LiteralPath $taskArchive)){Invoke-WebRequest -Uri $taskLock.windows.url -OutFile $taskArchive}
    if((Get-FileHash -LiteralPath $taskArchive).Hash -ne $taskLock.windows.archiveSha256){throw 'OCR安装包SHA256不符'}
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $taskZip=[IO.Compression.ZipFile]::OpenRead($taskArchive)
    try{
        foreach($taskEntry in $taskMissing|Where-Object {$_.path -like 'tools/ocr/*'}){
            $taskName=Split-Path -Leaf $taskEntry.path
            $taskZipPath=if($taskEntry.path -like '*/licenses/*'){"native-licenses/$taskName"}else{"runtimes/win-x64/native/$taskName"}
            $taskContent=$taskZip.GetEntry($taskZipPath)
            if(-not $taskContent){throw "安装包缺少$taskName"}
            $taskInput=$taskContent.Open();$taskOutput=[IO.File]::Create((Join-Path $taskRoot $taskEntry.path))
            try{$taskInput.CopyTo($taskOutput)}finally{$taskOutput.Dispose();$taskInput.Dispose()}
        }
    }finally{$taskZip.Dispose()}
    foreach($taskLanguage in $taskLock.tessdata.languages){
        $taskPath="tools/tessdata/$taskLanguage.traineddata"
        if(-not(Test-Path -LiteralPath $taskPath)){
            Invoke-WebRequest -Uri "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/$($taskLock.tessdata.revision)/$taskLanguage.traineddata" -OutFile $taskPath
        }
    }
}
foreach($taskEntry in $taskLock.files){if(-not(Test-LockedFile $taskEntry)){throw "OCR依赖缺失：$($taskEntry.path)"}}
$taskSandboxSource=(Resolve-Path -LiteralPath scripts/DocumentSandbox.cs).Path
$taskSandboxHash=(Get-FileHash -LiteralPath $taskSandboxSource).Hash
$taskSandboxExe=Join-Path $taskRoot 'tools\document-sandbox.exe'
if(-not(Test-Path -LiteralPath $taskSandboxExe) -or -not(Test-Path tools/document-sandbox.source.sha256) -or
    (Get-Content -Raw tools/document-sandbox.source.sha256).Trim() -ne $taskSandboxHash){
    $taskCompiler=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
    if(-not(Test-Path -LiteralPath $taskCompiler)){throw '缺少Windows文档进程隔离编译器，未启用非隔离解析回退'}
    & $taskCompiler /nologo /optimize+ /target:exe /platform:x64 "/out:$taskSandboxExe" $taskSandboxSource
    if($LASTEXITCODE -ne 0){throw 'Windows文档进程隔离组件编译失败'}
    [IO.File]::WriteAllText((Join-Path $taskRoot 'tools/document-sandbox.source.sha256'),$taskSandboxHash)
}
& tools/ocr/tesseract.exe --version
if($LASTEXITCODE -ne 0){throw 'OCR可执行依赖无法启动'}
Write-Output 'OCR文件与中英模型SHA256校验通过。用户上传时不会下载依赖。'
