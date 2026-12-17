variable "payment_mode" {
  type = string
  default = "demo"
  validation {
    condition = contains(["demo", "stripe"], var.payment_mode)
    error_message = "payment_mode must be demo or stripe."
  }
}
variable "image_uri" {
  type    = string
  default = ""
}
data "aws_caller_identity" "current" {}
resource "aws_ecr_repository" "api" {
  name                 = "eventhub-dev-api"
  image_tag_mutability = "IMMUTABLE"
  image_scanning_configuration { scan_on_push = true }
}
resource "aws_ecr_lifecycle_policy" "api" {
  repository = aws_ecr_repository.api.name
  policy     = jsonencode({ rules = [{ rulePriority = 1, description = "Keep ten images", selection = { tagStatus = "any", countType = "imageCountMoreThan", countNumber = 10 }, action = { type = "expire" } }] })
}
resource "aws_cognito_user_pool" "users" {
  name                     = "eventhub-dev-users"
  username_attributes      = ["email"]
  auto_verified_attributes = ["email"]
  password_policy {
    minimum_length    = 12
    require_lowercase = true
    require_uppercase = true
    require_numbers   = true
    require_symbols   = true
  }
}
resource "aws_cognito_user_pool_client" "web" {
  name                          = "eventhub-web"
  user_pool_id                  = aws_cognito_user_pool.users.id
  generate_secret               = false
  prevent_user_existence_errors = "ENABLED"
  explicit_auth_flows           = ["ALLOW_USER_SRP_AUTH", "ALLOW_REFRESH_TOKEN_AUTH"]
}
resource "aws_cognito_user_group" "admin" {
  name         = "Admins"
  user_pool_id = aws_cognito_user_pool.users.id
}
locals {
  tables = {
    events      = { pk = "eventId", sk = null, indexes = { category = { pk = "category", sk = "startAt" }, venue = { pk = "venue", sk = "startAt" }, status = { pk = "status", sk = "startAt" } } }
    seats       = { pk = "eventId", sk = "seatId", indexes = {} }
    orders      = { pk = "orderId", sk = null, indexes = { owner = { pk = "ownerId", sk = "createdAt" }, expiry = { pk = "status", sk = "expiresAt" } } }
    tickets     = { pk = "ticketId", sk = null, indexes = { owner = { pk = "ownerId", sk = "createdAt" }, order = { pk = "orderId", sk = "ticketId" } } }
    operations  = { pk = "operationId", sk = null, indexes = {} }
    connections = { pk = "connectionId", sk = null, indexes = { event = { pk = "eventId", sk = "connectionId" } } }
  }
}
resource "aws_dynamodb_table" "data" {
  for_each     = local.tables
  name         = "eventhub-dev-${each.key}"
  billing_mode = "PAY_PER_REQUEST"
  stream_enabled = each.key == "seats" && local.advanced_count == 1
  stream_view_type = each.key == "seats" && local.advanced_count == 1 ? "KEYS_ONLY" : null
  hash_key     = each.value.pk
  range_key    = each.value.sk
  dynamic "attribute" {
    for_each = toset(compact(concat([each.value.pk, each.value.sk], flatten([for i in values(each.value.indexes) : [i.pk, i.sk]]))))
    content {
      name = attribute.value
      type = attribute.value == "expiresAt" ? "N" : "S"
    }
  }
  dynamic "global_secondary_index" {
    for_each = each.value.indexes
    content {
      name            = global_secondary_index.key
      hash_key        = global_secondary_index.value.pk
      range_key       = global_secondary_index.value.sk
      projection_type = "ALL"
    }
  }
  dynamic "ttl" {
    for_each = contains(["operations", "connections"], each.key) ? [1] : []
    content {
      attribute_name = "ttl"
      enabled        = true
    }
  }
}
resource "aws_iam_role" "api" {
  name               = "eventhub-dev-api"
  assume_role_policy = jsonencode({ Version = "2012-10-17", Statement = [{ Effect = "Allow", Principal = { Service = "lambda.amazonaws.com" }, Action = "sts:AssumeRole" }] })
}
resource "aws_cloudwatch_log_group" "api" {
  name              = "/aws/lambda/eventhub-dev-api"
  retention_in_days = 7
}
resource "aws_iam_role_policy" "logs" {
  role   = aws_iam_role.api.id
  policy = jsonencode({ Version = "2012-10-17", Statement = [{ Effect = "Allow", Action = ["logs:CreateLogStream", "logs:PutLogEvents"], Resource = "${aws_cloudwatch_log_group.api.arn}:*" }] })
}
resource "aws_lambda_function" "api" {
  count                          = var.image_uri == "" ? 0 : 1
  function_name                  = "eventhub-dev-api"
  role                           = aws_iam_role.api.arn
  package_type                   = "Image"
  image_uri                      = var.image_uri
  architectures                  = ["x86_64"]
  memory_size                    = 512
  timeout                        = 30
  reserved_concurrent_executions = -1
  environment {
    variables = {
      EVENTHUB_ISSUER    = "https://cognito-idp.ap-southeast-2.amazonaws.com/${aws_cognito_user_pool.users.id}"
      EVENTHUB_CLIENT_ID = aws_cognito_user_pool_client.web.id
      EVENTHUB_PAYMENT_MODE = var.payment_mode
    }
  }
  depends_on = [aws_iam_role_policy.logs, aws_iam_role_policy.ticketing]
}
resource "aws_apigatewayv2_api" "api" {
  name          = "eventhub-dev-api"
  protocol_type = "HTTP"
  # Website and API use the same HTTPS origin; no cross-origin access required.
}
resource "aws_apigatewayv2_stage" "dev" {
  api_id      = aws_apigatewayv2_api.api.id
  name        = "$default"
  auto_deploy = true
  default_route_settings {
    throttling_burst_limit = 10
    throttling_rate_limit  = 5
  }
}
resource "aws_apigatewayv2_integration" "api" {
  count                  = var.image_uri == "" ? 0 : 1
  api_id                 = aws_apigatewayv2_api.api.id
  integration_type       = "AWS_PROXY"
  integration_uri        = local.canary_count == 1 ? aws_lambda_alias.live[0].invoke_arn : aws_lambda_function.api[0].invoke_arn
  payload_format_version = "2.0"
}
resource "aws_apigatewayv2_route" "health" {
  count     = var.image_uri == "" ? 0 : 1
  api_id    = aws_apigatewayv2_api.api.id
  route_key = "GET /health"
  target    = "integrations/${aws_apigatewayv2_integration.api[0].id}"
}
resource "aws_lambda_permission" "gateway" {
  count         = var.image_uri == "" ? 0 : 1
  statement_id  = "AllowHealthGateway"
  action        = "lambda:InvokeFunction"
  function_name = aws_lambda_function.api[0].function_name
  principal     = "apigateway.amazonaws.com"
  source_arn    = "${aws_apigatewayv2_api.api.execution_arn}/*/GET/health"
}
output "repository_url" { value = aws_ecr_repository.api.repository_url }
output "health_url" { value = "${aws_apigatewayv2_api.api.api_endpoint}/health" }
output "user_pool_id" { value = aws_cognito_user_pool.users.id }
output "user_pool_client_id" { value = aws_cognito_user_pool_client.web.id }

