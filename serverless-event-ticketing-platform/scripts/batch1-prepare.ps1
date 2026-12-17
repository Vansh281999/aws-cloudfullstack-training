$ErrorActionPreference = 'Stop'
function Check { if ($LASTEXITCODE -ne 0) { throw "Command failed: $LASTEXITCODE" } }
$env:AWS_PROFILE = 'capstone'
$env:AWS_DEFAULT_REGION = 'ap-southeast-2'
Set-Location (Join-Path $PSScriptRoot '..')
$path = $PWD.Path.Replace('\','/')
$linux = '/mnt/' + $path.Substring(0,1).ToLower() + $path.Substring(2)
aws sts get-caller-identity; Check
wsl -d podman-machine-default -u root -- podman build --platform linux/amd64 --format docker -f "$linux/backend/Containerfile.lambda" -t localhost/eventhub-lambda:batch1 "$linux/backend"; Check
wsl -d podman-machine-default -u root -- podman run --rm --entrypoint /bin/sh localhost/eventhub-lambda:batch1 -c 'ldd /app/eventhub'; Check
Push-Location infrastructure
try {
 terraform init; Check
 terraform fmt; Check
 terraform validate; Check
 terraform plan -out=batch1-foundation.tfplan; Check
} finally { Pop-Location }
