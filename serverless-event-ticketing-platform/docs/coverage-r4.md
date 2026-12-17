# R4: Java coverage and security regression tests

This test-only overlay targets the R3 source assembled from CP1, Batch2B, Batch2 Payments and UX Payment Update. It does not replace the POM, production code, infrastructure, CI configuration, or frontend.

Run from the EventHub project root:

```powershell
.\scripts\test-coverage-r4.ps1
```

The script runs the existing JaCoCo coverage-gate profile with `clean verify` and prints the class-wise and total counters if a fresh CSV exists. It fails if tests or the 85% Java line gate fail. It does not deploy anything.

New tests (33): InventoryCoverageTest (10), ReservationCoverageTest (9), TicketCoverageTest (3), PaymentCoverageTest (6), SecurityCoverageTest (5). The previous 25 tests are preserved (expected total 58 if all existing files are present). ControllerFixtures captures AWS SDK request builders on mocked DynamoDB clients and simulates transaction outcomes. SecurityCoverageTest starts a local Spring Boot server and a loopback JWKS server using an ephemeral RSA key; no Cognito account is required. Local loopback networking must be allowed. The DynamoDB factory test constructs and closes an SDK client without issuing a service request. Payment tests stub the Stripe call and do not retrieve actual SSM secrets.

Coverage is not yet measured on the target machine. Tests assert application-side conditions, but mocks do not prove DynamoDB's actual concurrency behavior. The Java JaCoCo gate counts line coverage only; branch and instruction metrics are reported separately. Python worker coverage, real Stripe webhook integration, live cloud authentication, concurrency/load, and CI/CD validation are separate tasks. No production source is changed or excluded to raise the score.
