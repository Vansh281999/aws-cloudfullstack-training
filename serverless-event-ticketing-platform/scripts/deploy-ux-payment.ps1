# Run from EventHub root. No new infrastructure is permitted by this script.
[CmdletBinding()]
param([string]$ImageUri = '')
$ErrorActionPreference = 'Stop'
$env:AWS_PROFILE = 'capstone'
$env:AWS_DEFAULT_REGION = 'ap-southeast-2'
$env:AWS_PAGER = ''
function Run([scriptblock]$Command) {
    & $Command
    if ($LASTEXITCODE -ne 0) { throw "External command failed (exit $LASTEXITCODE). Stop and inspect the preceding output." }
}
$settingsPath = Join-Path $PWD.Path 'infrastructure/deployment.auto.tfvars'
if (!(Test-Path $settingsPath) -or !(Test-Path 'infrastructure/terraform.tfstate') -or !(Test-Path 'infrastructure/web-origin.zip')) { throw 'Existing recovery deployment state is required.' }
$settings = [IO.File]::ReadAllText($settingsPath)
if ($settings -notmatch '(?m)^[ \t]*payment_mode[ \t]*=[ \t]*"demo"[ \t]*\r?$') { throw 'This deployment script requires demo mode.' }
$imagePattern = '(?m)^[ \t]*image_uri[ \t]*=[ \t]*"[^"]+"[ \t]*\r?$'
if ([regex]::Matches($settings,$imagePattern).Count -ne 1) { throw 'Expected one existing image_uri setting.' }
$account = (Run { aws sts get-caller-identity --query Account --output text }).Trim()
if ($account -ne '493634523912') { throw 'Wrong AWS account.' }
$state = @(Run { terraform '-chdir=infrastructure' state list })
if ($state -notcontains 'aws_lambda_function.api[0]' -or $state -notcontains 'aws_lambda_function.web_origin' -or $state -notcontains 'aws_s3_bucket.web') { throw 'Expected existing recovery deployment missing.' }
$site = (Run { terraform '-chdir=infrastructure' output -raw website_url }).Trim()
$bucket = (Run { terraform '-chdir=infrastructure' output -raw website_bucket }).Trim()
if ($site -ne 'https://l84nwqisk6.execute-api.ap-southeast-2.amazonaws.com' -or $bucket -ne 'eventhub-dev-web-493634523912-ap-southeast-2') { throw 'Unexpected website target.' }
$env:VITE_API_URL = $site
$env:VITE_USER_POOL_ID = (Run { terraform '-chdir=infrastructure' output -raw user_pool_id }).Trim()
$env:VITE_USER_POOL_CLIENT_ID = (Run { terraform '-chdir=infrastructure' output -raw user_pool_client_id }).Trim()
$env:VITE_PAYMENT_MODE = 'demo'
$env:VITE_STRIPE_PUBLISHABLE_KEY = ''
Run { mvn -f backend/pom.xml clean test }
Push-Location frontend
try { Run { npm ci }; Run { npm run build } } finally { Pop-Location }
if (!(Test-Path 'frontend/dist/index.html')) { throw 'Frontend build missing.' }
$registry = "$account.dkr.ecr.ap-southeast-2.amazonaws.com"
$repo = "$registry/eventhub-dev-api"
if (!$ImageUri) {
    $path = $PWD.Path.Replace('\','/')
    $linux = '/mnt/' + $path.Substring(0,1).ToLower() + $path.Substring(2)
    Run { wsl -d podman-machine-default -u root -- podman build --platform linux/amd64 --format docker -f "$linux/backend/Containerfile.lambda" -t localhost/eventhub-lambda:ux-payment "$linux/backend" }
    $tag = 'ux-payment-' + (Get-Date -Format 'yyyyMMddHHmmss')
    $ImageUri = "${repo}:${tag}"
    if ((Read-Host 'Type PUSH to upload the tested image to existing ECR (storage/scanning charges may apply)') -cne 'PUSH') { throw 'Cancelled before upload.' }
    $token = (Run { aws ecr get-authorization-token --query 'authorizationData[0].authorizationToken' --output text }).Trim()
    if (!$token) { throw 'ECR token missing.' }
    $tmp = [IO.Path]::GetTempFileName()
    try {
        $auth = @{auths=@{$registry=@{auth=$token}}} | ConvertTo-Json -Depth 5 -Compress
        [IO.File]::WriteAllText($tmp,$auth,[Text.Encoding]::ASCII)
        $p = $tmp.Replace('\','/')
        $linuxFile = '/mnt/' + $p.Substring(0,1).ToLower() + $p.Substring(2)
        Run { wsl -d podman-machine-default -u root -- podman tag localhost/eventhub-lambda:ux-payment $ImageUri }
        Run { wsl -d podman-machine-default -u root -- podman push --authfile $linuxFile $ImageUri }
    } finally {
        Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
        Remove-Variable token,auth -ErrorAction SilentlyContinue
    }
} else {
    if (!$ImageUri.StartsWith("${repo}:ux-payment-")) { throw 'Only an existing image from this update may be reused.' }
    $tag = $ImageUri.Substring($repo.Length+1)
}
Run { aws ecr describe-images --repository-name eventhub-dev-api --image-ids "imageTag=$tag" --query 'imageDetails[0].{Digest:imageDigest,Size:imageSizeInBytes}' }
Write-Host "RETRY IMAGE URI: $ImageUri"
Run { terraform '-chdir=infrastructure' validate }
Run { terraform '-chdir=infrastructure' plan -input=false "-var=image_uri=$ImageUri" '-out=ux-payment.tfplan' -no-color }
$plan = (Run { terraform '-chdir=infrastructure' show -json ux-payment.tfplan }) | ConvertFrom-Json
$unexpected = @($plan.resource_changes | Where-Object {
    $actions = $_.change.actions
    ($actions -contains 'create' -or $actions -contains 'delete') -or
    ($actions -contains 'update' -and $_.address -ne 'aws_lambda_function.api[0]')
})
if ($unexpected.Count -gt 0) { $unexpected | Select-Object address; throw 'Unexpected infrastructure changes. No apply performed.' }
if ((Read-Host 'Type APPLY to update existing Java Lambda and upload website') -cne 'APPLY') { throw 'Cancelled before deployment.' }
$backup = [IO.Path]::GetTempFileName()
Copy-Item -LiteralPath $settingsPath -Destination $backup -Force
Write-Host "Previous settings backup: $backup"
[IO.File]::WriteAllText($settingsPath,[regex]::Replace($settings,$imagePattern,"image_uri = `"$ImageUri`""),[Text.UTF8Encoding]::new($false))
Run { terraform '-chdir=infrastructure' apply -input=false ux-payment.tfplan }
Run { aws lambda wait function-updated --function-name eventhub-dev-api }
# Verify backend before changing the public index. Old hashed assets are retained.
$health = Invoke-RestMethod "$site/health"
$events = Invoke-RestMethod "$site/events"
if ($health.status -ne 'UP' -or $events.PSObject.Properties.Name -notcontains 'items') { throw 'Backend smoke checks failed. Website not uploaded.' }
Run { aws s3 sync frontend/dist "s3://$bucket" --exclude 'index.html' --cache-control 'public,max-age=31536000,immutable' --only-show-errors }
Run { aws s3 cp frontend/dist/index.html "s3://$bucket/index.html" --content-type 'text/html; charset=utf-8' --cache-control 'no-cache,max-age=0,must-revalidate' --only-show-errors }
$page = Invoke-WebRequest -UseBasicParsing -Uri "$site/"
if ($page.StatusCode -ne 200 -or $page.Content -notmatch 'id="root"') { throw 'Website HTML smoke check failed.' }
$assets = [regex]::Matches($page.Content,'(?:src|href)="(/assets/[^" ]+)"')
if (!$assets.Count) { throw 'No website asset references found.' }
foreach ($match in $assets) {
    $asset = Invoke-WebRequest -UseBasicParsing -Uri ($site + $match.Groups[1].Value)
    if ($asset.StatusCode -ne 200) { throw 'Website asset smoke check failed.' }
}
$status = 0
try { $status = (Invoke-WebRequest -UseBasicParsing -Uri "$site/orders").StatusCode } catch { if ($_.Exception.Response) { $status = [int]$_.Exception.Response.StatusCode } else { throw } }
if ($status -ne 401) { throw "Expected anonymous orders HTTP 401, got $status." }
Write-Host "WEBSITE: $site"
Write-Host 'UX AND PAYMENT UPDATE DEPLOYED. Authenticated success/decline tests remain to be performed.'
