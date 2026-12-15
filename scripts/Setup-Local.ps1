$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
New-Item -ItemType Directory -Path work,tools -Force | Out-Null
& "$PSScriptRoot/Setup-Model.ps1"
if(-not(Test-Path work\postgres\bin\postgres.exe)) {
    $package='https://repo.maven.apache.org/maven2/io/zonky/test/postgres/embedded-postgres-binaries-windows-amd64/16.16.0/embedded-postgres-binaries-windows-amd64-16.16.0.jar'
    Invoke-WebRequest $package -OutFile work\postgres-bundle.zip
    $digest=(Invoke-WebRequest "$package.sha1").Content.Trim()
    if((Get-FileHash work\postgres-bundle.zip -Algorithm SHA1).Hash.ToLowerInvariant() -ne $digest.ToLowerInvariant()) {throw 'PostgreSQL bundle checksum mismatch'}
    Expand-Archive -LiteralPath work\postgres-bundle.zip -DestinationPath work\postgres
    tar.exe -xf work\postgres\postgres-windows-x86_64.txz -C work\postgres
    if($LASTEXITCODE -ne 0) {throw 'PostgreSQL unpack failed'}
}
if(-not(Test-Path work\pg-password.txt)) {[IO.File]::WriteAllText((Join-Path (Get-Location).Path 'work\pg-password.txt'),[guid]::NewGuid().ToString('N'))}
if(-not(Test-Path work\pgdata\PG_VERSION)) {
    & work\postgres\bin\initdb.exe -D work\pgdata -U postgres --encoding=UTF8 --locale=C --auth=scram-sha-256 --pwfile=work\pg-password.txt
    if($LASTEXITCODE -ne 0) {throw 'Database initialization failed'}
}
& work\postgres\bin\pg_ctl.exe status -D work\pgdata | Out-Null
if($LASTEXITCODE -ne 0) {& work\postgres\bin\pg_ctl.exe start -D work\pgdata -w -l work\postgres.log -o '-h 127.0.0.1 -p 55435'}
$env:DB_PASSWORD=[IO.File]::ReadAllText((Join-Path (Get-Location).Path 'work\pg-password.txt')).Trim()
& .\mvnw.cmd -q dependency:copy-dependencies '-DincludeArtifactIds=postgresql' '-DoutputDirectory=work/jdbc'
if($LASTEXITCODE -ne 0) {throw 'JDBC dependency download failed'}
$driver=Get-ChildItem work\jdbc -Filter '*.jar' | Select-Object -First 1
java.exe --class-path $driver.FullName scripts\CreateDatabase.java
if($LASTEXITCODE -ne 0) {throw 'Database creation failed'}
Write-Output 'Local PostgreSQL and NER model are ready.'
