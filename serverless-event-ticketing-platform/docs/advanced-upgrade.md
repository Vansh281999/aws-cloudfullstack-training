# EventHub advanced syllabus upgrade — R3

## Scope and known limitations

This package is an additive upgrade for the successful Batch 4 recovery plus UX payment deployment. It carries the R2 frontend forward. It does not change `deployment.auto.tfvars`, existing account data, the S3 website origin or Java application image. The payment and cache route integrations change in place, so smoke-test after apply. Keep the existing Terraform state and worker archive. No native build is necessary for the initial deployment.

* Step Functions: the public demo payment route uses an API Gateway Cognito JWT authorizer, a Python gateway, synchronous Express state machine and conditional DynamoDB worker. The gateway validates `token_use`, `client_id` and subject in the verified claims and does not send the JWT to Step Functions. The state machine checks the reservation, chooses confirm/decline, and commits a single atomic transaction. Existing orders are compatible, repeated matching outcomes replay, and failure releases only owned seats. The Java Stripe branch remains in the original backend; real Stripe integration is not verified. Step Functions orchestration is for demo mode, not live Stripe. QR generation remains in native Java. CloudWatch Express logs are enabled without execution data.
* WebSocket: public, read-only event subscriptions are allowed only for published events. DynamoDB seat stream triggers a non-VPC worker, which sends a minimal event ID invalidation message. The React client refreshes the seat API and retains 8-second polling/reconnect fallback. No personal order information is transmitted. Stream propagation is eventual, delivery may duplicate or fail, and no 50K capacity claim is made. The connections table TTL cleans up abandoned subscriptions. Public socket abuse controls and scale testing are still needed before production.
* Redis (explicit opt-in): one Redis OSS 7.1 `cache.t4g.micro` node, TLS, at-rest encryption, private security groups and subnets, no NAT; network-isolated cache access uses a VPC Lambda with a free DynamoDB gateway endpoint. Redis has a three-second cache TTL, strong DynamoDB reads on misses or `fresh=1`, and database fallback on Redis transport errors. Cache never controls reservation writes. This is a small non-HA development node with ongoing charges; obtain IBM/AWS authorization first and check regional availability. AWS service/instance restrictions may prevent creating it.
* Java JaCoCo 0.8.13 measures line coverage over the entire Java module with an optional 85% gate. Eleven extra Java tests are included. Seventeen Python worker tests are included; mock tests check transaction shape and logic, not actual concurrency. Java tests have not been compiled here; no coverage result is claimed. Python worker coverage must also be evaluated independently if a whole-system coverage threshold is required.
* Canary: optional `live` Lambda alias plus CodeDeploy 10%/5-minute configuration and rollback alarms, GitHub Actions CI and OIDC deployment role scoped to one repository's main branch. Only the native Java API gets this canary; Python workers and frontend are deployed with Terraform and static asset upload. Initial alias requires an existing published version; the GitHub role requires an existing verified GitHub OIDC provider. The pipeline will not deploy if the coverage gate fails. Actual execution, IAM permissions and rollback need verification. Low traffic may not exercise a canary sufficiently. Do not expose or commit AWS credentials or state.
* Still outside scope: actual Stripe test credentials, CloudFront account verification, 50K concurrent-user load, PDF/email/SQS/SNS, scheduled expiry reconciliation, full analytics and paginated catalog. Existing seat expiration/reclaim semantics remain. Existing native Java reservation endpoint still requires a server-side past-event check before production.

## 1. Deploy core advanced features

Extract this ZIP into the existing EventHub project root, not a new project. From that directory:

```powershell
.\scripts\deploy-advanced.ps1
```

Review the Terraform plan. The script rejects all deletes/replacements, unexpected updates and the wrong AWS account. Enter APPLY only after reviewing resources and potential charges. It preserves previous enabled options when retried. `infrastructure/advanced.auto.tfvars.json` is written only after approval. If apply fails, inspect the error and retain state; retry with same options, do not destroy. The final smoke checks cover public health, events, unauthenticated payment rejection and exact deployed asset hashes. Frontend release marker: `eventhub-advanced-r3`.

To enable Redis in the same run (or after core has passed), use this instead, only after cost approval:

```powershell
.\scripts\deploy-advanced.ps1 -EnableRedis
```

Do not manually edit `enable_redis=false` after enabling it; that would request infrastructure deletion. Decommissioning is a separate reviewed Terraform change. The script verifies MISS -> HIT on the first published event when one exists; no event means the cache smoke check is skipped. `?fresh=1` bypasses cache and is for display refresh only.

## 2. Coverage and actual acceptance tests

```powershell
mvn -f backend/pom.xml clean verify
Start-Process (Resolve-Path 'backend/target/site/jacoco/index.html').Path
mvn -f backend/pom.xml -Pcoverage-gate verify
```

The last command is expected to fail if line coverage is below 85%. Do not weaken the gate or exclude uncovered classes to pass. Open the report and add tests for uncovered controllers, error paths, ownership and transaction behavior. Python worker tests run with the deployment, or separately with `python -m unittest discover -s tests/advanced -v`.

Verify with two independent browser sessions and actual customer accounts: choose the same available seat, reserve in both sessions (one must fail), simulate decline on the winning reservation, confirm the seat reappears in the other browser, reserve again, then confirm payment. Verify one ticket per paid seat, no ticket after decline, repeated payment does not duplicate tickets, and duplicate entry validation is rejected. The footer must show R3 and the seat map should show `Live updates + fallback`. Use Step Functions console for `eventhub-dev-demo-payment` and CloudWatch `/aws/vendedlogs/states/eventhub-dev-demo-payment` to observe the workflow. Never print bearer tokens or private data.

## 3. Optional canary setup

Only after core smoke checks and with authorization, publish the currently tested Java Lambda image (this creates a version, not a new function):

```powershell
$env:AWS_PROFILE='capstone'; $env:AWS_DEFAULT_REGION='ap-southeast-2'
$version = aws lambda publish-version --function-name eventhub-dev-api --query Version --output text
$version
```

If no changed code/configuration can be published, use `aws lambda list-versions-by-function --function-name eventhub-dev-api` and select a numeric version that corresponds to the current tested image (verify with `aws lambda get-function --function-name eventhub-dev-api --qualifier <version> --query Code.ResolvedImageUri`). Do not select an old version by guess. If `live` already exists, retain existing advanced settings instead of creating a new alias.

```powershell
.\scripts\deploy-advanced.ps1 -CanaryVersion $version
```

This switches the native API integration to the `live` alias (not the demo workflow route or optional Redis route). Once enabled, older deployment scripts that update `$LATEST` will NOT change live API traffic. Use the canary release procedure for subsequent native updates.

For GitHub Actions, ensure the repository is the parent of this EventHub folder, on main, and the IAM GitHub OIDC provider exists. Do not create a provider or trust a repository without administrator approval. Set the exact GitHub `owner/repository` name locally:

```powershell
$repo = Read-Host 'Exact GitHub owner/repository'
$oidc = 'arn:aws:iam::493634523912:oidc-provider/token.actions.githubusercontent.com'
aws iam get-open-id-connect-provider --open-id-connect-provider-arn $oidc
# Continue only if it exists and has the sts.amazonaws.com client ID.
.\scripts\deploy-advanced.ps1 -CanaryVersion $version -GitHubRepository $repo -OidcProviderArn $oidc
terraform '-chdir=infrastructure' output -raw github_canary_role_arn
```

Copy the workflow to the actual repository root (from the EventHub folder):

```powershell
New-Item -ItemType Directory -Force ../.github/workflows | Out-Null
if (Test-Path ../.github/workflows/eventhub-canary.yml) { throw 'Existing workflow: review rather than overwrite' }
Copy-Item ci/eventhub-canary.yml ../.github/workflows/eventhub-canary.yml
```

In the GitHub repository, Settings -> Secrets and variables -> Actions -> Variables, set `EVENTHUB_CANARY_ROLE_ARN` to the Terraform output. Review git diff and commit only EventHub source/tests, Terraform configuration, the worker ZIP, workflow and CI script. Exclude state, plans, `.terraform`, secrets, `node_modules`, `target` and the previous product catalog. Push only to an authorized IBM/project repository. The pipeline runs tests and uploads Java coverage on push/PR; deployments require explicit workflow dispatch with deploy=true on main and passing 85% gate. GitHub OIDC replaces static AWS credentials. The deployment job builds the image on a Linux runner, publishes a candidate, probes its health/events/anonymous orders, invokes CodeDeploy and verifies the alias. The alarm can trigger rollback during deployment. If the public deployment later fails, explicitly roll back via approved CodeDeploy workflow/operations. Record the deployment ID and candidate version as evidence.

After a successful CI deployment, update `image_uri` in your local `deployment.auto.tfvars` to the printed CI image before another Terraform apply, to prevent `$LATEST` drift. The alias is owned by CodeDeploy, not Terraform. Do not prune ECR images still used by published live or rollback versions; the existing keep-ten policy needs review before repeated CI releases. Use one deployment at a time, never simultaneously with local Terraform. CI test status is not canary deployment evidence until the dispatch actually succeeds.

## References

* AWS Step Functions StartSyncExecution: https://docs.aws.amazon.com/step-functions/latest/apireference/API_StartSyncExecution.html
* AWS ElastiCache TLS: https://docs.aws.amazon.com/AmazonElastiCache/latest/dg/in-transit-encryption.html
* AWS Lambda alias routing: https://docs.aws.amazon.com/lambda/latest/dg/configuring-alias-routing.html
* AWS CodeDeploy AppSpec: https://docs.aws.amazon.com/codedeploy/latest/userguide/reference-appspec-file-structure-resources.html
