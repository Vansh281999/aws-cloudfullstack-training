# Run from EventHub root after the failed Batch 4 apply. No rebuild or ECR push.
$ErrorActionPreference = 'Stop'
$env:AWS_PROFILE = 'capstone'
$env:AWS_DEFAULT_REGION = 'ap-southeast-2'
$env:AWS_PAGER = ''
function Run([scriptblock]$Command) {
    & $Command
    if ($LASTEXITCODE -ne 0) { throw "External command failed (exit $LASTEXITCODE). Stop and inspect the preceding output." }
}
if (-not (Test-Path 'infrastructure/terraform.tfstate') -or -not (Test-Path 'infrastructure/deployment.auto.tfvars')) { throw 'Existing Terraform state and deployment settings are required.' }
if (-not (Test-Path 'frontend/dist/index.html')) { throw 'Existing Batch 4 production frontend build is required.' }
if (-not (Test-Path 'infrastructure/web-origin.zip')) { throw 'Recovery package not extracted completely.' }
$account = (Run { aws sts get-caller-identity --query Account --output text }).Trim()
if ($account -ne '493634523912') { throw 'Wrong AWS account.' }
$image = '493634523912.dkr.ecr.ap-southeast-2.amazonaws.com/eventhub-dev-api:batch4-mode-20261217204435'
$settings = Get-Content 'infrastructure/deployment.auto.tfvars' -Raw
if ($settings -notmatch ('(?m)^\s*image_uri\s*=\s*"'+[regex]::Escape($image)+'"\s*$') -or $settings -notmatch '(?m)^\s*payment_mode\s*=\s*"demo"\s*$') { throw 'Unexpected deployment settings. Preserve state and report the mismatch.' }
$deployed = (Run { aws lambda get-function --function-name eventhub-dev-api --query Code.ImageUri --output text }).Trim()
if ($deployed -ne $image) { throw 'Unexpected deployed Java image. Do not rebuild or replace it automatically.' }
$state = @(Run { terraform '-chdir=infrastructure' state list })
if ($state -notcontains 'aws_s3_bucket.web' -or $state -notcontains 'aws_cloudfront_origin_access_control.web') { throw 'Expected partially-created S3 and OAC resources missing from state.' }
if ($state -contains 'aws_cloudfront_distribution.web' -or $state -contains 'aws_s3_bucket_policy.web') { throw 'CloudFront or bucket policy is present in state. Stop for review.' }
Run { terraform '-chdir=infrastructure' fmt }
Run { terraform '-chdir=infrastructure' validate }
Run { terraform '-chdir=infrastructure' plan -input=false '-out=batch4-recovery.tfplan' -no-color }
$plan = (Run { terraform '-chdir=infrastructure' show -json batch4-recovery.tfplan }) | ConvertFrom-Json
$deletes = @($plan.resource_changes | Where-Object { $_.change.actions -contains 'delete' })
if ($deletes.Count -gt 0) { $deletes | Select-Object address; throw 'Plan contains deletion or replacement. No apply performed.' }
$cf = @($plan.resource_changes | Where-Object { $_.type -eq 'aws_cloudfront_distribution' -and $_.change.actions -contains 'create' })
if ($cf.Count -gt 0) { throw 'Unexpected CloudFront creation. No apply performed.' }
Write-Host 'Review the saved plan: remaining API routes and a small static-file Lambda with read-only S3 access. Usage charges may apply.'
if ((Read-Host 'Type APPLY to approve the recovery plan') -cne 'APPLY') { throw 'Cancelled before apply.' }
Run { terraform '-chdir=infrastructure' apply -input=false batch4-recovery.tfplan }
Run { aws lambda wait function-active-v2 --function-name eventhub-dev-web-origin }
$site = (Run { terraform '-chdir=infrastructure' output -raw website_url }).Trim()
$bucket = (Run { terraform '-chdir=infrastructure' output -raw website_bucket }).Trim()
if ($site -ne 'https://l84nwqisk6.execute-api.ap-southeast-2.amazonaws.com') { throw 'Unexpected site URL.' }
Run { aws s3 sync frontend/dist "s3://$bucket" --exclude 'index.html' --cache-control 'public,max-age=31536000,immutable' --only-show-errors }
Run { aws s3 cp frontend/dist/index.html "s3://$bucket/index.html" --content-type 'text/html; charset=utf-8' --cache-control 'no-cache,max-age=0,must-revalidate' --only-show-errors }
Write-Host "PUBLIC WEBSITE: $site"
$passed = $false
for ($attempt=1; $attempt -le 5; $attempt++) {
    try {
        $page = Invoke-WebRequest -UseBasicParsing -Uri "$site/"
        if ($page.StatusCode -ne 200 -or $page.Content -notmatch 'id="root"') { throw 'Expected React HTML missing.' }
        $assets = [regex]::Matches($page.Content, '(?:src|href)="(/assets/[^" ]+)"')
        if ($assets.Count -eq 0) { throw 'No frontend asset references found.' }
        foreach ($match in $assets) {
            $asset = Invoke-WebRequest -UseBasicParsing -Uri ($site + $match.Groups[1].Value)
            if ($asset.StatusCode -ne 200) { throw 'Asset did not return HTTP 200.' }
        }
        $health = Invoke-RestMethod "$site/health"
        $events = Invoke-RestMethod "$site/events"
        if ($health.status -ne 'UP' -or -not ($events.PSObject.Properties.Name -contains 'items')) { throw 'API response mismatch.' }
        $protected = 0
        try { $protected = (Invoke-WebRequest -UseBasicParsing -Uri "$site/orders").StatusCode } catch { if ($_.Exception.Response) { $protected = [int]$_.Exception.Response.StatusCode } else { throw } }
        if ($protected -ne 401) { throw "Expected orders HTTP 401, got $protected." }
        $passed = $true
        $health | ConvertTo-Json -Compress
        $events | ConvertTo-Json -Depth 5 -Compress
        break
    } catch {
        Write-Host "Smoke check attempt ${attempt}: $($_.Exception.Message)"
        if ($attempt -lt 5) { Start-Sleep -Seconds 5 }
    }
}
if (-not $passed) { throw 'Public smoke checks did not pass. Report the error; do not rebuild the Java image.' }
Write-Host 'PUBLIC SMOKE TESTS PASSED. Demo checkout; no real charges. End-to-end authenticated booking still needs testing.'
