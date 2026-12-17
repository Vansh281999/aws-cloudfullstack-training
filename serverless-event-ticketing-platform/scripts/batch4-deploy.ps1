# Run from the EventHub root. Requires organization-approved script execution.
[CmdletBinding()]
param([string]$ImageUri = '', [ValidateSet('demo','stripe')][string]$PaymentMode = 'demo')
$ErrorActionPreference = 'Stop'
$env:AWS_PROFILE = 'capstone'
$env:AWS_DEFAULT_REGION = 'ap-southeast-2'
$env:AWS_PAGER = ''
function Run([scriptblock]$Command) {
    & $Command
    if ($LASTEXITCODE -ne 0) { throw "External command failed (exit $LASTEXITCODE). Stop and inspect the preceding output." }
}
function Save-StripeParameter([string]$Name, [string]$Prefix) {
    $secure = Read-Host "Enter $Name (hidden)" -AsSecureString
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    $tmp = [IO.Path]::GetTempFileName()
    try {
        $value = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr)
        if (-not $value.StartsWith($Prefix)) { throw "Expected $Prefix prefix. No parameter was written." }
        $payload = @{Name="/eventhub/dev/$Name"; Type='SecureString'; Tier='Standard'; Value=$value; Overwrite=$true} | ConvertTo-Json -Compress
        [IO.File]::WriteAllText($tmp, $payload, [Text.UTF8Encoding]::new($false))
        # Do not use --debug or echo this file. The response contains version only.
        Run { aws ssm put-parameter --cli-input-json "file://$tmp" --query Version --output text }
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)
        Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
        Remove-Variable value,payload -ErrorAction SilentlyContinue
        $secure.Dispose()
    }
}
if (-not (Test-Path 'infrastructure/terraform.tfstate') -or -not (Test-Path 'infrastructure/deployment.auto.tfvars')) { throw 'Existing local Terraform state and image tfvars are required. Do not initialize a fresh deployment.' }
if (-not (Test-Path 'backend/src/main/java/com/eventhub/PaymentController.java') -or -not (Test-Path 'frontend/package.json')) { throw 'Run in the EventHub root after all earlier batches.' }
$account = (Run { aws sts get-caller-identity --query Account --output text }).Trim()
if ($account -ne '493634523912') { throw 'Wrong AWS account; no changes made.' }
$registry = "$account.dkr.ecr.ap-southeast-2.amazonaws.com"
$repo = "$registry/eventhub-dev-api"
Run { terraform '-chdir=infrastructure' init -input=false }
Run { terraform '-chdir=infrastructure' fmt }
Run { terraform '-chdir=infrastructure' validate }
$healthUrl = (Run { terraform '-chdir=infrastructure' output -raw health_url }).Trim()
$api = $healthUrl -replace '/health$',''
$pool = (Run { terraform '-chdir=infrastructure' output -raw user_pool_id }).Trim()
$client = (Run { terraform '-chdir=infrastructure' output -raw user_pool_client_id }).Trim()
if ($api -ne 'https://l84nwqisk6.execute-api.ap-southeast-2.amazonaws.com') { throw 'Unexpected existing API endpoint.' }
$publicKey = ''
if ($PaymentMode -eq 'stripe') {
    Write-Host "Stripe test webhook URL: $api/payments/webhook"
    $publicKey = Read-Host 'Stripe test publishable key (pk_test_...)'
    if (-not $publicKey.StartsWith('pk_test_')) { throw 'Test publishable key required.' }
} else {
    Write-Host 'DEMO payment mode: no Stripe credentials, no real charges.'
}
$env:VITE_PAYMENT_MODE = $PaymentMode
$env:VITE_API_URL = $api
$env:VITE_USER_POOL_ID = $pool
$env:VITE_USER_POOL_CLIENT_ID = $client
$env:VITE_STRIPE_PUBLISHABLE_KEY = $publicKey
Run { mvn -f backend/pom.xml clean test }
Push-Location frontend
try {
    Run { npm ci }
    Run { npm run build }
} finally { Pop-Location }
if (-not (Test-Path 'frontend/dist/index.html')) { throw 'Frontend build missing.' }
if (-not $ImageUri) {
    $path = $PWD.Path.Replace('\','/')
    $linux = '/mnt/' + $path.Substring(0,1).ToLower() + $path.Substring(2)
    Run { wsl -d podman-machine-default -u root -- podman build --platform linux/amd64 --format docker -f "$linux/backend/Containerfile.lambda" -t localhost/eventhub-lambda:batch4-demo "$linux/backend" }
    $tag = 'batch4-mode-' + (Get-Date -Format 'yyyyMMddHHmmss')
    $ImageUri = "${repo}:${tag}"
    Write-Host 'Next step uploads an image to existing ECR (storage/scanning may incur charges). No new infrastructure yet.'
    if ((Read-Host 'Type PUSH to approve ECR upload') -cne 'PUSH') { throw 'Upload cancelled.' }
    $token = (Run { aws ecr get-authorization-token --query 'authorizationData[0].authorizationToken' --output text }).Trim()
    if (-not $token) { throw 'ECR token missing.' }
    $tmp = [IO.Path]::GetTempFileName()
    try {
        $auth = @{auths=@{$registry=@{auth=$token}}} | ConvertTo-Json -Depth 5 -Compress
        [IO.File]::WriteAllText($tmp,$auth,[Text.Encoding]::ASCII)
        $p = $tmp.Replace('\','/')
        $linuxFile = '/mnt/' + $p.Substring(0,1).ToLower() + $p.Substring(2)
        Run { wsl -d podman-machine-default -u root -- podman tag localhost/eventhub-lambda:batch4-demo $ImageUri }
        Run { wsl -d podman-machine-default -u root -- podman push --authfile $linuxFile $ImageUri }
    } finally {
        Remove-Item -LiteralPath $tmp -Force -ErrorAction SilentlyContinue
        Remove-Variable token,auth -ErrorAction SilentlyContinue
    }
} else {
    if (-not $ImageUri.StartsWith("${repo}:batch4-mode-")) { throw 'Only an existing Batch 4 image from this ECR repository may be reused.' }
    $tag = $ImageUri.Substring($repo.Length+1)
}
Run { aws ecr describe-images --repository-name eventhub-dev-api --image-ids "imageTag=$tag" --query 'imageDetails[0].{Digest:imageDigest,Size:imageSizeInBytes}' }
Write-Host "Image URI (save for retry): $ImageUri"
Run { terraform '-chdir=infrastructure' plan -input=false "-var=image_uri=$ImageUri" "-var=payment_mode=$PaymentMode" '-out=batch4.tfplan' -no-color }
$plan = (Run { terraform '-chdir=infrastructure' show -json batch4.tfplan }) | ConvertFrom-Json
$deletes = @($plan.resource_changes | Where-Object { $_.change.actions -contains 'delete' })
if ($deletes.Count -gt 0) { $deletes | Select-Object address; throw 'Plan contains deletion/replacement. No apply performed.' }
Write-Host 'Review the plan above. New S3 and CloudFront resources, API routes and IAM permissions are expected. Usage charges may apply; no Redis or NAT is created.'
if ((Read-Host 'Type APPLY to approve the saved plan (and Stripe parameters only in Stripe mode)') -cne 'APPLY') { throw 'Deployment cancelled before apply.' }
if ($PaymentMode -eq 'stripe') {
    Save-StripeParameter 'STRIPE_SECRET_KEY' 'sk_test_'
    Save-StripeParameter 'STRIPE_WEBHOOK_SECRET' 'whsec_'
}
# Persist the image before apply so partial apply cannot accidentally plan deletion on retry.
# The previous tfvars is copied outside git, in the system temp directory.
$backup = [IO.Path]::GetTempFileName()
Copy-Item -LiteralPath 'infrastructure/deployment.auto.tfvars' -Destination $backup -Force
Write-Host "Previous image configuration backup: $backup"
[IO.File]::WriteAllText((Join-Path $PWD.Path 'infrastructure/deployment.auto.tfvars'), "image_uri = `"$ImageUri`"`npayment_mode = `"$PaymentMode`"`n", [Text.UTF8Encoding]::new($false))
Run { terraform '-chdir=infrastructure' apply -input=false batch4.tfplan }
Run { aws lambda wait function-updated --function-name eventhub-dev-api }
$site = (Run { terraform '-chdir=infrastructure' output -raw website_url }).Trim()
$bucket = (Run { terraform '-chdir=infrastructure' output -raw website_bucket }).Trim()
$distribution = (Run { terraform '-chdir=infrastructure' output -raw website_distribution_id }).Trim()
# Upload hashed assets before replacing index. Preserve old assets for existing browser sessions.
Run { aws s3 sync frontend/dist "s3://$bucket" --exclude 'index.html' --cache-control 'public,max-age=31536000,immutable' --only-show-errors }
Run { aws s3 cp frontend/dist/index.html "s3://$bucket/index.html" --content-type 'text/html; charset=utf-8' --cache-control 'no-cache,max-age=0,must-revalidate' --only-show-errors }
$invalid = (Run { aws cloudfront create-invalidation --distribution-id $distribution --paths '/index.html' '/' --query 'Invalidation.Id' --output text }).Trim()
Run { aws cloudfront wait invalidation-completed --distribution-id $distribution --id $invalid }
Write-Host "PUBLIC WEBSITE: $site"
Write-Host "API: $api"
Write-Host "PAYMENT MODE: $PaymentMode"
Invoke-RestMethod "$api/health" | ConvertTo-Json -Compress
Invoke-RestMethod "$api/events" | ConvertTo-Json -Depth 6 -Compress
$preflight = Invoke-WebRequest -UseBasicParsing -Method Options -Uri "$api/reservations" -Headers @{Origin=$site; 'Access-Control-Request-Method'='POST'; 'Access-Control-Request-Headers'='authorization,content-type,idempotency-key'}
if ($preflight.Headers['Access-Control-Allow-Origin'] -ne $site) { throw 'CORS preflight origin mismatch.' }
if ((Invoke-WebRequest -UseBasicParsing -Uri $site).StatusCode -ne 200) { throw 'Website did not return HTTP 200.' }
$protectedStatus = 0
try { $protectedStatus = (Invoke-WebRequest -UseBasicParsing -Uri "$api/orders").StatusCode } catch { if ($_.Exception.Response) { $protectedStatus = [int]$_.Exception.Response.StatusCode } else { throw } }
if ($protectedStatus -ne 401) { throw "Expected unauthenticated orders to return 401; received $protectedStatus." }
Write-Host 'PUBLIC SMOKE TESTS PASSED. Sign up, confirm email, grant the intended admin account Admins membership, then test booking in the selected payment mode.'
