$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
function Check-Exit { if ($LASTEXITCODE -ne 0) { throw "Command failed: $LASTEXITCODE" } }
Push-Location "$root/backend"
try { mvn test; Check-Exit } finally { Pop-Location }
Push-Location "$root/frontend"
try { npm install; Check-Exit; npm run build; Check-Exit } finally { Pop-Location }
Push-Location "$root/infrastructure"
try { terraform init -backend=false; Check-Exit; terraform fmt -check; Check-Exit; terraform validate; Check-Exit } finally { Pop-Location }
Write-Host 'CP1 local checks passed. No AWS deployment performed.'
