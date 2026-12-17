# Keep existing Batch 1 resource addresses and state.
resource "aws_iam_role_policy" "ticketing" {
  name = "eventhub-ticketing-data"
  role = aws_iam_role.api.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat([
      {
        Effect = "Allow"
        Action = ["dynamodb:GetItem", "dynamodb:Query", "dynamodb:PutItem", "dynamodb:UpdateItem", "dynamodb:ConditionCheckItem"]
        Resource = flatten([for k in ["events", "seats", "orders", "tickets"] : [aws_dynamodb_table.data[k].arn, "${aws_dynamodb_table.data[k].arn}/index/*"]])
      }
    ], var.payment_mode == "stripe" ? [{
        Effect = "Allow"
        Action = ["ssm:GetParameter"]
        Resource = [for name in ["STRIPE_SECRET_KEY", "STRIPE_WEBHOOK_SECRET"] : "arn:aws:ssm:ap-southeast-2:${data.aws_caller_identity.current.account_id}:parameter/eventhub/dev/${name}"]
      }] : [])
  })
}
locals {
  ticketing_routes = toset([
    "GET /events", "GET /events/{id}", "GET /events/{id}/seats",
    "POST /admin/events", "PUT /admin/events/{id}/seats", "POST /admin/events/{id}/publish",
    "POST /reservations", "GET /orders", "GET /orders/{id}", "POST /orders/{id}/cancel",
    "POST /orders/{id}/payment", "POST /payments/webhook", "GET /tickets", "GET /tickets/{id}/qr",
    "POST /admin/tickets/{id}/validate"
  ])
}
resource "aws_apigatewayv2_route" "ticketing" {
  for_each = var.image_uri == "" ? toset([]) : local.ticketing_routes
  api_id = aws_apigatewayv2_api.api.id
  route_key = each.key
  target = "integrations/${each.key == "POST /orders/{id}/payment" && local.advanced_count == 1 ? aws_apigatewayv2_integration.payment[0].id : each.key == "GET /events/{id}/seats" && local.redis_count == 1 ? aws_apigatewayv2_integration.cache[0].id : aws_apigatewayv2_integration.api[0].id}"
  authorization_type = each.key == "POST /orders/{id}/payment" && local.advanced_count == 1 ? "JWT" : "NONE"
  authorizer_id = each.key == "POST /orders/{id}/payment" && local.advanced_count == 1 ? aws_apigatewayv2_authorizer.payment[0].id : null
  # JWT validation is performed by Spring Security, including token_use and client_id.
}
resource "aws_lambda_permission" "ticketing_gateway" {
  for_each = var.image_uri == "" ? toset([]) : local.ticketing_routes
  statement_id = "Ticketing-${substr(sha1(each.key), 0, 20)}"
  action = "lambda:InvokeFunction"
  function_name = aws_lambda_function.api[0].function_name
  principal = "apigateway.amazonaws.com"
  source_arn = "${aws_apigatewayv2_api.api.execution_arn}/*/${replace(replace(each.key, " /", "/"), "{id}", "*")}"
}
resource "aws_s3_bucket" "web" {
  bucket = "eventhub-dev-web-${data.aws_caller_identity.current.account_id}-ap-southeast-2"
  force_destroy = false
}
resource "aws_s3_bucket_public_access_block" "web" {
  bucket = aws_s3_bucket.web.id
  block_public_acls = true
  block_public_policy = true
  ignore_public_acls = true
  restrict_public_buckets = true
}
resource "aws_s3_bucket_server_side_encryption_configuration" "web" {
  bucket = aws_s3_bucket.web.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}
resource "aws_cloudfront_origin_access_control" "web" {
  name = "eventhub-dev-web"
  origin_access_control_origin_type = "s3"
  signing_behavior = "always"
  signing_protocol = "sigv4"
}
# Retain the already-created CloudFront origin access control in state.
# No distribution or CloudFront bucket policy is created until AWS verification.
resource "aws_cloudwatch_log_group" "web_origin" {
  name = "/aws/lambda/eventhub-dev-web-origin"
  retention_in_days = 7
}
resource "aws_iam_role" "web_origin" {
  name = "eventhub-dev-web-origin"
  assume_role_policy = jsonencode({Version = "2012-10-17", Statement = [{Effect = "Allow", Principal = {Service = "lambda.amazonaws.com"}, Action = "sts:AssumeRole"}]})
}
resource "aws_iam_role_policy" "web_origin" {
  name = "read-static-website"
  role = aws_iam_role.web_origin.id
  policy = jsonencode({Version = "2012-10-17", Statement = [
    {Effect = "Allow", Action = ["s3:GetObject"], Resource = ["${aws_s3_bucket.web.arn}/index.html", "${aws_s3_bucket.web.arn}/assets/*"]},
    {Effect = "Allow", Action = ["logs:CreateLogStream", "logs:PutLogEvents"], Resource = "${aws_cloudwatch_log_group.web_origin.arn}:*"}
  ]})
}
resource "aws_lambda_function" "web_origin" {
  function_name = "eventhub-dev-web-origin"
  role = aws_iam_role.web_origin.arn
  runtime = "python3.12"
  handler = "handler.handler"
  filename = "${path.module}/web-origin.zip"
  source_code_hash = filebase64sha256("${path.module}/web-origin.zip")
  memory_size = 128
  timeout = 10
  environment {
    variables = { WEBSITE_BUCKET = aws_s3_bucket.web.id }
  }
  depends_on = [aws_iam_role_policy.web_origin]
}
resource "aws_apigatewayv2_integration" "web_origin" {
  api_id = aws_apigatewayv2_api.api.id
  integration_type = "AWS_PROXY"
  integration_uri = aws_lambda_function.web_origin.invoke_arn
  payload_format_version = "2.0"
}
locals {
  web_routes = { "GET /" = "GET/", "GET /assets/{proxy+}" = "GET/assets/*" }
}
resource "aws_apigatewayv2_route" "web_origin" {
  for_each = local.web_routes
  api_id = aws_apigatewayv2_api.api.id
  route_key = each.key
  target = "integrations/${aws_apigatewayv2_integration.web_origin.id}"
}
resource "aws_lambda_permission" "web_origin" {
  for_each = local.web_routes
  statement_id = "WebOrigin-${substr(sha1(each.key), 0, 16)}"
  action = "lambda:InvokeFunction"
  function_name = aws_lambda_function.web_origin.function_name
  principal = "apigateway.amazonaws.com"
  source_arn = "${aws_apigatewayv2_api.api.execution_arn}/*/${each.value}"
}
output "api_url" { value = aws_apigatewayv2_api.api.api_endpoint }
output "website_url" { value = aws_apigatewayv2_api.api.api_endpoint }
output "website_bucket" { value = aws_s3_bucket.web.id }
