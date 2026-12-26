param([switch]$Build)
$ErrorActionPreference='Stop'
Set-Location -LiteralPath $PSScriptRoot
$databasePasswordFile=Join-Path $PSScriptRoot 'work\runtime-db-password.txt'
if(-not(Test-Path -LiteralPath $databasePasswordFile)) {
    throw 'Run scripts/Initialize-LocalRuntime.ps1 after backup and isolated upgrade verification.'
}
$env:DB_PASSWORD=[IO.File]::ReadAllText($databasePasswordFile).Trim()
$env:DB_USER='freight_runtime'
$env:FLYWAY_ENABLED='false'
$env:BATCH_SCHEMA_INITIALIZE='never'
$userFile=Join-Path $PSScriptRoot 'work\local-users.json'
if(-not(Test-Path -LiteralPath $userFile)) {
    @{admin=[guid]::NewGuid().ToString('N');reviewer=[guid]::NewGuid().ToString('N');viewer=[guid]::NewGuid().ToString('N')} | ConvertTo-Json | Set-Content -LiteralPath $userFile
}
$users=[IO.File]::ReadAllText($userFile) | ConvertFrom-Json
$env:ADMIN_PASSWORD=''
$env:REVIEWER_PASSWORD=''
$env:VIEWER_PASSWORD=''
$env:NER_MODEL=Join-Path $PSScriptRoot 'tools\en-ner-person.bin'
& (Join-Path $PSScriptRoot 'work\postgres\bin\pg_ctl.exe') status -D (Join-Path $PSScriptRoot 'work\pgdata') | Out-Null
if($LASTEXITCODE -ne 0) {
    & (Join-Path $PSScriptRoot 'work\postgres\bin\pg_ctl.exe') start -D (Join-Path $PSScriptRoot 'work\pgdata') -w -l (Join-Path $PSScriptRoot 'work\postgres.log') -o '-h 127.0.0.1 -p 55435'
    if($LASTEXITCODE -ne 0) { throw 'Local PostgreSQL failed to start.' }
}
if($Build) {
    & .\mvnw.cmd package '-Daudit.testcontainers=true'
    if($LASTEXITCODE -ne 0) { throw 'Build failed.' }
}
$response=$null
try { $response=Invoke-WebRequest -UseBasicParsing 'http://127.0.0.1:8086/health' -TimeoutSec 2 } catch {}
if($response -and $response.StatusCode -eq 200) { Write-Output 'http://127.0.0.1:8086';exit 0 }
$java=(Get-Command java.exe).Source
$process=Start-Process -FilePath $java -ArgumentList @('-jar','legacy-host/target/legacy-host-1.0.0.jar') -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -RedirectStandardOutput (Join-Path $PSScriptRoot 'work\app.log') -RedirectStandardError (Join-Path $PSScriptRoot 'work\app-error.log') -PassThru
$process.Id | Set-Content work\app.pid
for($attempt=0;$attempt -lt 45;$attempt++) {
    try {
        $response=Invoke-WebRequest -UseBasicParsing 'http://127.0.0.1:8086/health' -TimeoutSec 2
        if($response.StatusCode -eq 200) { Write-Output 'http://127.0.0.1:8086';Write-Output 'Local login credentials: work/local-users.json';exit 0 }
    } catch {}
    Start-Sleep -Seconds 1
}
throw 'Application is not ready. See work/app.log and work/app-error.log.'
