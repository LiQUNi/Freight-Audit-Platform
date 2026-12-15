$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
# Idempotent: keep existing values, only append the keys a current Compose file needs.
# Existing database accounts are never changed by rewriting .env.
$taskExisting=@{}
if(Test-Path -LiteralPath '.env'){
    foreach($taskLine in Get-Content -LiteralPath '.env'){
        if($taskLine -match '^\s*([A-Z0-9_]+)\s*=(.*)$'){$taskExisting[$Matches[1]]=$Matches[2]}
    }
}
$taskDefaults=[ordered]@{
    DB_PASSWORD=[guid]::NewGuid().ToString('N')
    RUNTIME_DB_PASSWORD=[guid]::NewGuid().ToString('N')
    ADMIN_PASSWORD=[guid]::NewGuid().ToString('N')
    REVIEWER_PASSWORD=[guid]::NewGuid().ToString('N')
    VIEWER_PASSWORD=[guid]::NewGuid().ToString('N')
    DEEPSEEK_API_KEY=''
    DEEPSEEK_BASE_URL='https://api.deepseek.com'
    DEEPSEEK_MODEL='deepseek-v4-flash'
    OTEL_ENABLED='false'
}
$taskAdded=@()
foreach($taskKey in $taskDefaults.Keys){
    if(-not $taskExisting.ContainsKey($taskKey)){
        $taskExisting[$taskKey]=$taskDefaults[$taskKey]
        $taskAdded+=$taskKey
    }
}
$taskExisting.Keys | ForEach-Object {"$_=$($taskExisting[$_])"} | Set-Content -LiteralPath '.env' -Encoding ascii
New-Item -ItemType Directory -Path '.secrets' -Force | Out-Null
if(-not(Test-Path -LiteralPath '.secrets\admin-password')){
    [IO.File]::WriteAllText((Join-Path (Get-Location).Path '.secrets\admin-password'),$taskExisting['ADMIN_PASSWORD'])
}
if($taskAdded.Count -eq 0){Write-Output 'Compose configuration already complete; no values changed.'}
else{Write-Output ('Added missing keys: '+($taskAdded -join ', ')+'. Existing values were kept.')}
Write-Output 'Login credentials are in .env. Changing .env does not change already initialized database accounts.'
