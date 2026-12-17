# EventHub – UX, demo declines and account roles

This patch is for the deployed Batch 4 recovery configuration. It overwrites only the payment controller, its unit test class, and the frontend source/style. No infrastructure definitions or existing DynamoDB data are replaced. Run from the EventHub project root:

```powershell
.\scripts\deploy-ux-payment.ps1
```

The script runs Maven tests, builds the frontend, builds a native image, requests ECR upload approval, and plans an in-place Lambda update. It rejects infrastructure additions, deletions, replacements and changes to resources other than the Java API Lambda. It uploads hashed assets first and index.html last. If failure occurs after ECR upload, reuse the printed image URI with `-ImageUri '...'` to avoid a second native build. Do not rerun Batch 4 deployment or recovery scripts. Preserve Terraform state and tfvars. Corporate script restrictions must not be bypassed.

## Demo payment outcomes

POST `/orders/{id}/payment?outcome=success` retains previous behaviour. The default outcome remains success, so the prior frontend remains compatible. `outcome=declined` is supported only in demo mode. The caller must own the order. One conditional DynamoDB transaction sets `PAYMENT_FAILED`, stores `SIMULATED_DECLINE`, and releases all seats only if still reserved by that order and unexpired. There are no ticket writes. A duplicate decline returns the same result. A concurrent payment winner cannot be overwritten; the transaction is all-or-nothing. Declined reservations are terminal: customers make a fresh reservation for a new attempt. No real money or Stripe calls occur in demo mode.

## Accounts

Public signup creates customers only. Cognito sends an email confirmation code; the user verifies the account then signs in. The new UI supports the invited user's first-login password challenge (including the existing required email attribute if requested). All users have the same Cognito pool and client; admin rights come exclusively from the `Admins` group in a valid access token. Never add an admin toggle to public signup. Customer booking endpoints verify the token subject against the order or ticket owner. Admin endpoints verify the group server-side; hiding buttons is not authorization. An admin retains ordinary customer capabilities, but does not automatically obtain access to other customers' private order histories. The current admin API supports creation/publishing and entry validation, not user promotion, event deletion, sales totals, refunds, or cross-account order listings.

### Grant admin rights

Have a trusted person sign up and verify their email first. An authorized AWS operator then uses Cognito's Users page to add that exact account to `Admins`, or use the CLI below. Never elevate an unverified or ambiguous account. The person signs out and back in afterward to refresh group claims. Remove admin rights through Cognito when no longer needed; existing access tokens may retain old claims until expiry. For urgent revocation, also use appropriate Cognito session revocation and note locally validated JWTs may remain usable until expiry.

```powershell
$env:AWS_PROFILE = 'capstone'
$env:AWS_DEFAULT_REGION = 'ap-southeast-2'
$pool = 'ap-southeast-2_3H9xaVRlP'
aws cognito-idp list-users --user-pool-id $pool --query "Users[].{Username:Username,Status:UserStatus,Enabled:Enabled,Email:Attributes[?Name=='email'].Value|[0],Verified:Attributes[?Name=='email_verified'].Value|[0]}" --output table
# Copy the actual Username of the verified, confirmed, enabled account (not necessarily its email).
$username = Read-Host 'Verified Cognito Username'
aws cognito-idp admin-add-user-to-group --user-pool-id $pool --username $username --group-name Admins
```

## End-to-end checklist

1. Use a new customer account, not your administrator, to verify role separation. The admin navigation must be hidden; direct admin API requests with customer JWT must return 403.
2. Reserve two available seats; select Declined payment; verify PAYMENT_FAILED in order history, no new tickets, both seats available to another customer.
3. Reserve those seats again, select Successful payment; verify PAID, SOLD seats and QR tickets.
4. Confirm the admin can validate a ticket once and a repeat produces conflict; check customer cannot read another customer's order or QR.
5. Confirm no Stripe keys or card details are needed in demo mode. Test expiry and concurrency separately. The tests added to this patch inspect mocked DynamoDB transactions; they do not replace real integration tests.

## Limits

No new AWS services, no Redis, WebSockets, Step Functions, sales analytics, PDF tickets or email notifications in this patch. Current API pagination limits still apply. The updated catalog metric shows only loaded published events. Actual Stripe integration remains unverified. The deployment is a demo, not a production payment system.
