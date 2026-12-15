$ErrorActionPreference='Stop'
Set-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
& .\Stop-Local.ps1
& .\mvnw.cmd verify '-Daudit.testcontainers=true'
if($LASTEXITCODE -ne 0) {throw 'Build and verification failed'}
docker build -f Dockerfile.jar -t java-freight-audit-app .
if($LASTEXITCODE -ne 0) {throw 'Runtime image build failed'}
docker compose --profile observability up -d --no-build
if($LASTEXITCODE -ne 0) {throw 'Compose startup failed'}
