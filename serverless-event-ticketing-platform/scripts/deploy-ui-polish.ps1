# EventHub frontend-only update; no Terraform, native image, or database writes.
$ErrorActionPreference = 'Stop'
$env:AWS_PROFILE = 'capstone'
$env:AWS_DEFAULT_REGION = 'ap-southeast-2'
$env:AWS_PAGER = ''
function Run([scriptblock]$Command) { & $Command; if ($LASTEXITCODE -ne 0) { throw "External command failed (exit $LASTEXITCODE)" } }
if (!(Test-Path 'frontend/src/main.jsx') -or !(Test-Path 'infrastructure/terraform.tfstate')) { throw 'Run from the EventHub project root.' }
if ((Get-Content 'frontend/src/main.jsx' -Raw) -notmatch 'eventhub-ui-r2') { throw 'New UI source not extracted.' }
$account = (Run { aws sts get-caller-identity --query Account --output text }).Trim()
if ($account -ne '493634523912') { throw 'Unexpected AWS account.' }
$site = (Run { terraform '-chdir=infrastructure' output -raw website_url }).Trim()
$bucket = (Run { terraform '-chdir=infrastructure' output -raw website_bucket }).Trim()
if ($site -ne 'https://l84nwqisk6.execute-api.ap-southeast-2.amazonaws.com' -or $bucket -ne 'eventhub-dev-web-493634523912-ap-southeast-2') { throw 'Unexpected deployment target.' }
$env:VITE_API_URL = $site
$env:VITE_USER_POOL_ID = (Run { terraform '-chdir=infrastructure' output -raw user_pool_id }).Trim()
$env:VITE_USER_POOL_CLIENT_ID = (Run { terraform '-chdir=infrastructure' output -raw user_pool_client_id }).Trim()
$env:VITE_PAYMENT_MODE = 'demo'
$env:VITE_STRIPE_PUBLISHABLE_KEY = ''
Push-Location frontend
try { if (!(Test-Path 'node_modules/.bin/vite.cmd')) { Run { npm ci } }; Run { npm run build } } finally { Pop-Location }
$dist = Join-Path $PWD.Path 'frontend/dist'
$index = Join-Path $dist 'index.html'
$refs = [regex]::Matches([IO.File]::ReadAllText($index),'(?:src|href)="(/assets/[^" ]+)"')
if ($refs.Count -lt 2) { throw 'Expected hashed frontend assets.' }
$js = @(Get-ChildItem (Join-Path $dist 'assets') -Filter '*.js' | Where-Object { (Get-Content $_.FullName -Raw) -match 'eventhub-ui-r2' })
if ($js.Count -lt 1) { throw 'New release marker not found in built JavaScript.' }
Write-Host "TARGET: $site (existing private S3 bucket $bucket)"
if ((Read-Host 'Type UPLOAD to publish the frontend update') -cne 'UPLOAD') { throw 'Cancelled before upload.' }
# Upload hashed assets before replacing the index. Retain old assets for open sessions.
Run { aws s3 sync $dist "s3://$bucket" --exclude 'index.html' --cache-control 'public,max-age=31536000,immutable' --only-show-errors }
Run { aws s3 cp $index "s3://$bucket/index.html" --content-type 'text/html; charset=utf-8' --cache-control 'no-cache,max-age=0,must-revalidate' --only-show-errors }
function Verify-File([string]$Local,[string]$Remote) {
    $tmp = [IO.Path]::GetTempFileName()
    try {
        Invoke-WebRequest -UseBasicParsing -Uri $Remote -Headers @{'Cache-Control'='no-cache';'Accept-Encoding'='identity'} -OutFile $tmp
        $expected = (Get-FileHash -Algorithm SHA256 -LiteralPath $Local).Hash
        $actual = (Get-FileHash -Algorithm SHA256 -LiteralPath $tmp).Hash
        if ($expected -ne $actual) { throw "Live content differs from local build: $Remote" }
        Write-Host "VERIFIED SHA256: $Remote"
    } finally { Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue }
}
Verify-File $index "$site/"
foreach ($ref in $refs) { $path = $ref.Groups[1].Value; Verify-File (Join-Path $dist $path.TrimStart('/')) ($site + $path) }
Write-Host 'UI RELEASE VERIFIED: eventhub-ui-r2' -ForegroundColor Green
Write-Host 'Open the website in a fresh private window and check the footer release marker.'
