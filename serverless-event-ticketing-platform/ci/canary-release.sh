#!/usr/bin/env bash
set -euo pipefail
: "${IMAGE:?}" "${FUNCTION:?}"
CURRENT=$(aws lambda get-alias --function-name "$FUNCTION" --name live --query FunctionVersion --output text)
[[ "$CURRENT" =~ ^[0-9]+$ ]]
aws lambda update-function-code --function-name "$FUNCTION" --image-uri "$IMAGE" >/dev/null
aws lambda wait function-updated --function-name "$FUNCTION"
TARGET=$(aws lambda publish-version --function-name "$FUNCTION" --query Version --output text)
[[ "$TARGET" =~ ^[0-9]+$ && "$TARGET" != "$CURRENT" ]]
# Exercise exact candidate version before directing any public traffic to it.
python - <<'PY'
import json
for path in ('/health','/events','/orders'):
    ev={'version':'2.0','routeKey':'GET '+path,'rawPath':path,'rawQueryString':'','headers':{'host':'l84nwqisk6.execute-api.ap-southeast-2.amazonaws.com'},'requestContext':{'accountId':'493634523912','apiId':'l84nwqisk6','domainName':'l84nwqisk6.execute-api.ap-southeast-2.amazonaws.com','domainPrefix':'l84nwqisk6','http':{'method':'GET','path':path,'protocol':'HTTP/1.1','sourceIp':'127.0.0.1','userAgent':'eventhub-ci'},'requestId':'ci','routeKey':'GET '+path,'stage':'$default','timeEpoch':0},'isBase64Encoded':False}
    with open('probe-'+path[1:]+'.json','w') as f:json.dump(ev,f)
PY
for endpoint in health events orders; do
  aws lambda invoke --function-name "$FUNCTION" --qualifier "$TARGET" --cli-binary-format raw-in-base64-out --payload "file://probe-$endpoint.json" "result-$endpoint.json" >/dev/null
  python - "$endpoint" <<'PY'
import json,sys
p=sys.argv[1]; r=json.load(open('result-'+p+'.json')); assert r['statusCode']==(401 if p=='orders' else 200),r
if p=='health': assert json.loads(r['body'])['status']=='UP'
if p=='events': assert 'items' in json.loads(r['body'])
PY
done
python - "$FUNCTION" "$CURRENT" "$TARGET" <<'PY'
import json,sys,hashlib
f,c,t=sys.argv[1:]; body=json.dumps({'version':0.0,'Resources':[{'EventHubFunction':{'Type':'AWS::Lambda::Function','Properties':{'Name':f,'Alias':'live','CurrentVersion':c,'TargetVersion':t}}}]},separators=(',',':'))
with open('revision.json','w') as w:json.dump({'revisionType':'AppSpecContent','appSpecContent':{'content':body,'sha256':hashlib.sha256(body.encode()).hexdigest()}},w)
PY
ID=$(aws deploy create-deployment --application-name eventhub-dev-api --deployment-group-name eventhub-dev-canary --revision file://revision.json --query deploymentId --output text)
echo "CodeDeploy ID: $ID"
aws deploy wait deployment-successful --deployment-id "$ID"
aws deploy get-deployment --deployment-id "$ID" --query 'deploymentInfo.{Status:status,DeploymentId:deploymentId}'
test "$(aws lambda get-alias --function-name "$FUNCTION" --name live --query FunctionVersion --output text)" = "$TARGET"
echo "CANARY COMPLETE version=$TARGET image=$IMAGE"
echo 'Before another Terraform apply, sync image_uri in deployment.auto.tfvars to the image above.'
