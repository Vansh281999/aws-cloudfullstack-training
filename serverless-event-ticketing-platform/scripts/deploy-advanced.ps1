[CmdletBinding()]
param([switch]$EnableRedis, [string]$CanaryVersion='', [string]$GitHubRepository='', [string]$OidcProviderArn='')
$ErrorActionPreference='Stop'
$env:AWS_PROFILE='capstone'; $env:AWS_DEFAULT_REGION='ap-southeast-2'; $env:AWS_PAGER=''
function Run([scriptblock]$Command) { & $Command; if ($LASTEXITCODE -ne 0) { throw "External command failed ($LASTEXITCODE)" } }
if (!(Test-Path 'infrastructure/terraform.tfstate') -or !(Test-Path 'infrastructure/deployment.auto.tfvars')) { throw 'Existing EventHub root and state required.' }
if ((Run { aws sts get-caller-identity --query Account --output text }).Trim() -ne '493634523912') { throw 'Wrong AWS account.' }
$existing=[IO.File]::ReadAllText((Join-Path $PWD.Path 'infrastructure/deployment.auto.tfvars'))
if ($existing -notmatch '(?m)^\s*payment_mode\s*=\s*"demo"\s*$' -or $existing -notmatch '(?m)^\s*image_uri\s*=\s*"493634523912\.dkr\.ecr\.ap-southeast-2\.amazonaws\.com/eventhub-dev-api:[^"]+"') { throw 'Existing demo image settings required.' }
$state=@(Run { terraform '-chdir=infrastructure' state list })
if ($state -notcontains 'aws_lambda_function.api[0]' -or $state -notcontains 'aws_s3_bucket.web') { throw 'Expected deployed resources missing.' }
$settings='infrastructure/advanced.auto.tfvars.json'
# Preserve opt-in settings on retry; never silently disable a deployed feature.
$config=@{enable_advanced=$true;enable_redis=$false;canary_initial_version='';github_repository='';github_oidc_provider_arn=''}
if (Test-Path $settings) { $old=Get-Content $settings -Raw | ConvertFrom-Json; foreach($k in @($config.Keys)){if($old.PSObject.Properties.Name -contains $k){$config[$k]=$old.$k}} }
if ($EnableRedis) { $config.enable_redis=$true }
if ($CanaryVersion) { if ($CanaryVersion -notmatch '^\d+$') { throw 'Use a published numeric Lambda version.' }; $config.canary_initial_version=$CanaryVersion }
if ($GitHubRepository) { if ($GitHubRepository -notmatch '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$') { throw 'Expected owner/repository.' }; $config.github_repository=$GitHubRepository }
if ($OidcProviderArn) { if ($OidcProviderArn -ne 'arn:aws:iam::493634523912:oidc-provider/token.actions.githubusercontent.com') { throw 'Unexpected OIDC provider.' }; $config.github_oidc_provider_arn=$OidcProviderArn }
if ([bool]$config.github_repository -ne [bool]$config.github_oidc_provider_arn -or ($config.github_repository -and !$config.canary_initial_version)) { throw 'GitHub setup requires repository, OIDC ARN and published canary version.' }
if ($config.canary_initial_version) { Run { aws lambda get-function-configuration --function-name eventhub-dev-api --qualifier $config.canary_initial_version --query '{Version:Version,State:State}' } }
Run { python -m unittest discover -s tests/advanced -v }
# The bundled worker ZIP contains handler.py only. Refresh it only if the source changes.
$worker='infrastructure/advanced-worker.zip'
if (!(Test-Path $worker) -or (Get-Item 'infrastructure/advanced-worker/handler.py').LastWriteTimeUtc -gt (Get-Item $worker).LastWriteTimeUtc) { Compress-Archive -LiteralPath 'infrastructure/advanced-worker/handler.py' -DestinationPath $worker -Force }
Run { terraform '-chdir=infrastructure' init -input=false }
Run { terraform '-chdir=infrastructure' validate }
$varsPath=Join-Path ([IO.Path]::GetTempPath()) ('eventhub-'+[guid]::NewGuid().ToString()+'.tfvars.json')
try {
 [IO.File]::WriteAllText($varsPath,($config|ConvertTo-Json -Compress),[Text.UTF8Encoding]::new($false))
 Run { terraform '-chdir=infrastructure' plan -input=false "-var-file=$varsPath" '-out=advanced.tfplan' -no-color }
 $plan=(Run { terraform '-chdir=infrastructure' show -json advanced.tfplan })|ConvertFrom-Json
 $deletes=@($plan.resource_changes|Where-Object {$_.change.actions -contains 'delete'})
 if($deletes.Count){$deletes|Select-Object address;throw 'Plan includes deletion/replacement. No apply performed.'}
 $allowedUpdates=@('aws_dynamodb_table.data["seats"]','aws_apigatewayv2_route.ticketing["POST /orders/{id}/payment"]','aws_apigatewayv2_route.ticketing["GET /events/{id}/seats"]','aws_apigatewayv2_integration.api[0]')
 $unexpected=@($plan.resource_changes|Where-Object {$_.change.actions -contains 'update' -and $_.address -notin $allowedUpdates -and $_.address -notmatch '^aws_(lambda_function|iam_role_policy|sfn_state_machine|lambda_event_source_mapping)\.(payment_|seat_|cache_reader|github_canary)'})
 if($unexpected.Count){$unexpected|Select-Object address;throw 'Unexpected changes. Check image_uri drift and current state before applying.'}
 Write-Host "Redis enabled: $($config.enable_redis) (ongoing instance charges when true). Canary: $($config.canary_initial_version). No native image rebuild."
 if((Read-Host 'Review the plan and charges. Type APPLY to continue') -cne 'APPLY'){throw 'Cancelled before infrastructure changes.'}
 # Persist desired settings before apply to enable safe retries after partial apply.
 [IO.File]::WriteAllText((Join-Path $PWD.Path $settings),($config|ConvertTo-Json),[Text.UTF8Encoding]::new($false))
 Run { terraform '-chdir=infrastructure' apply -input=false advanced.tfplan }
} finally { Remove-Item $varsPath -Force -ErrorAction SilentlyContinue }
$site=(Run { terraform '-chdir=infrastructure' output -raw website_url }).Trim()
$bucket=(Run { terraform '-chdir=infrastructure' output -raw website_bucket }).Trim()
$env:VITE_API_URL=$site; $env:VITE_USER_POOL_ID=(Run { terraform '-chdir=infrastructure' output -raw user_pool_id }).Trim(); $env:VITE_USER_POOL_CLIENT_ID=(Run { terraform '-chdir=infrastructure' output -raw user_pool_client_id }).Trim(); $env:VITE_PAYMENT_MODE='demo'; $env:VITE_STRIPE_PUBLISHABLE_KEY=''; $env:VITE_WS_URL=(Run { terraform '-chdir=infrastructure' output -raw websocket_url }).Trim()
if ($site -ne 'https://l84nwqisk6.execute-api.ap-southeast-2.amazonaws.com' -or $bucket -ne 'eventhub-dev-web-493634523912-ap-southeast-2') {throw 'Unexpected site target.'}
Push-Location frontend
try { if (!(Test-Path 'node_modules/.bin/vite.cmd')) { Run { npm ci } }; Run { npm run build } } finally { Pop-Location }
$index='frontend/dist/index.html'; $refs=[regex]::Matches([IO.File]::ReadAllText((Join-Path $PWD.Path $index)),'(?:src|href)="(/assets/[^" ]+)"')
if($refs.Count -lt 2){throw 'Frontend assets missing.'}
$health=Invoke-RestMethod "$site/health"; $events=Invoke-RestMethod "$site/events"
if($health.status -ne 'UP' -or $events.PSObject.Properties.Name -notcontains 'items'){throw 'API smoke check failed; frontend not uploaded.'}
$status=0;try{$status=(Invoke-WebRequest -UseBasicParsing -Uri "$site/orders/00000000-0000-0000-0000-000000000000/payment" -Method POST).StatusCode}catch{if($_.Exception.Response){$status=[int]$_.Exception.Response.StatusCode}else{throw}}
if($status -ne 401){throw "Anonymous payment must return 401, got $status"}
if($config.enable_redis -and @($events.items).Count -gt 0){$event=$events.items[0].eventId;$first=Invoke-RestMethod "$site/events/$event/seats?fresh=1";$second=Invoke-RestMethod "$site/events/$event/seats";Write-Host "REDIS SMOKE: $($first.cache) -> $($second.cache)";if($first.cache -ne 'MISS' -or $second.cache -ne 'HIT'){throw 'Redis cache not verified; inspect worker logs.'}}
Run { aws s3 sync frontend/dist "s3://$bucket" --exclude 'index.html' --cache-control 'public,max-age=31536000,immutable' --only-show-errors }
Run { aws s3 cp $index "s3://$bucket/index.html" --content-type 'text/html; charset=utf-8' --cache-control 'no-cache,max-age=0,must-revalidate' --only-show-errors }
function Verify-File([string]$Local,[string]$Remote){$tmp=[IO.Path]::GetTempFileName();try{Invoke-WebRequest -UseBasicParsing -Uri $Remote -Headers @{'Cache-Control'='no-cache';'Accept-Encoding'='identity'} -OutFile $tmp;if((Get-FileHash $Local).Hash -ne (Get-FileHash $tmp).Hash){throw "Live asset mismatch: $Remote"}}finally{Remove-Item $tmp -Force -ErrorAction SilentlyContinue}}
Verify-File $index "$site/";foreach($ref in $refs){$p=$ref.Groups[1].Value;Verify-File (Join-Path 'frontend/dist' $p.TrimStart('/')) ($site+$p)}
Write-Host "PUBLIC WEBSITE: $site";Write-Host "WEBSOCKET: $env:VITE_WS_URL";Write-Host 'ADVANCED INFRASTRUCTURE AND UI SMOKE CHECKS PASSED. Authenticated payment and two-browser seat tests still required.'
