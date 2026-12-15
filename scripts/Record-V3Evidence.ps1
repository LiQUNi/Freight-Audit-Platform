$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$directory='reports/v3/verification'
New-Item -ItemType Directory -Path $directory -Force | Out-Null
$artifact='work/v3/compile/target/java-freight-audit-1.0.0.jar'
$digest=(Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash.ToLowerInvariant()
$running=(docker exec audit-v3-web sha256sum /app/app.jar).Split(' ')[0]
if($LASTEXITCODE -ne 0 -or $running -ne $digest){throw 'Preview artifact differs from tested artifact'}
$tests=Get-ChildItem work/v3/compile/target/surefire-reports/TEST-*.xml | ForEach-Object {
    [xml]$test=Get-Content $_.FullName -Raw
    @{name=$test.testsuite.name;tests=[int]$test.testsuite.tests;failures=[int]$test.testsuite.failures;errors=[int]$test.testsuite.errors;skipped=[int]$test.testsuite.skipped}
}
if(@($tests|Where-Object {$_.failures -gt 0 -or $_.errors -gt 0}).Count){throw 'Tests failed'}
Get-ChildItem src,fixtures -Recurse -File | Get-FileHash -Algorithm SHA256 | ForEach-Object {
    $relative=$_.Path.Substring((Get-Location).Path.Length+1)
    $copy=Join-Path work/v3/compile $relative
    if(-not(Test-Path -LiteralPath $copy) -or (Get-FileHash -LiteralPath $copy -Algorithm SHA256).Hash -ne $_.Hash){
        throw "Verified copy differs from source $relative"
    }
    [pscustomobject]@{path=$relative;sha256=$_.Hash.ToLowerInvariant()}
} | Export-Csv -LiteralPath "$directory/source.csv" -NoTypeInformation -Encoding utf8
$liveStatus='NOT_RUN'
if(Test-Path reports/v3/deepseek/live/result.json){
    $liveReport=Get-Content reports/v3/deepseek/live/result.json -Raw|ConvertFrom-Json
    if($liveReport.status -eq 'EXECUTED' -and $liveReport.arithmeticMismatchDetected -and $liveReport.contract.termsCorrect -and $liveReport.dispute.valid){
        $liveStatus='EXECUTED_SMOKE_ONLY; see reports/v3/deepseek/live'
    }
}
@{checkedAt=[DateTime]::UtcNow.ToString('o');artifactSha256=$digest;previewMatches=$true;tests=$tests;liveModel=$liveStatus;performanceTarget='NOT_VERIFIED';userDeployment='8087 remains V2'} |
    ConvertTo-Json -Depth 8 | Set-Content -LiteralPath "$directory/result.json" -Encoding utf8
Write-Output 'Recorded source, artifact and test evidence.'
