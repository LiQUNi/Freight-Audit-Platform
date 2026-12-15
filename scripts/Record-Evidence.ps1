$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
$root=(Get-Location).Path
$files=Get-ChildItem src,fixtures -Recurse -File | Sort-Object FullName
$hashes=[ordered]@{}
foreach($file in $files) {$relative=$file.FullName.Substring($root.Length+1).Replace('\','/');$hashes[$relative]=(Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}
$hashes['pom.xml']=(Get-FileHash pom.xml -Algorithm SHA256).Hash.ToLowerInvariant()
$combined=[Text.Encoding]::UTF8.GetBytes(($hashes | ConvertTo-Json -Compress))
$aggregate=[Security.Cryptography.SHA256]::Create()
$sourceDigest=([BitConverter]::ToString($aggregate.ComputeHash($combined))).Replace('-','').ToLowerInvariant()
$tests=Get-ChildItem target/surefire-reports/TEST-*.xml | ForEach-Object {
    [xml]$xml=Get-Content $_.FullName -Raw
    @{name=$xml.testsuite.name;tests=[int]$xml.testsuite.tests;failures=[int]$xml.testsuite.failures;errors=[int]$xml.testsuite.errors;skipped=[int]$xml.testsuite.skipped;seconds=[double]$xml.testsuite.time}
}
$jarDigest=(Get-FileHash target/java-freight-audit-1.0.0.jar -Algorithm SHA256).Hash.ToLowerInvariant()
$runtimeDigest=(docker compose exec -T app sha256sum /app/app.jar).Split(' ')[0].Trim()
if($jarDigest -ne $runtimeDigest) {throw 'Running Docker JAR differs from verified local artifact'}
$cpu=Get-CimInstance Win32_Processor | Select-Object -First 1
@{recordedAt=[DateTime]::UtcNow.ToString('o');sourceManifestSha256=$sourceDigest;files=$hashes;artifactSha256=$jarDigest;dockerArtifactMatches=$true;tests=$tests;machine=@{os=[Environment]::OSVersion.VersionString;cpu=$cpu.Name;logicalProcessors=$cpu.NumberOfLogicalProcessors};liveModel='NOT_RUN';productionBenefit='NOT_MEASURED'} | ConvertTo-Json -Depth 10 | Set-Content reports/verification.json -Encoding utf8
Write-Output 'Recorded source and artifact hashes, actual test totals and environment; no credentials included.'
