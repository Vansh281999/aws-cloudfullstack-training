# Epic: Event Ticketing Platform
Draft backlog; not created in Jira.

| ID | Area | Story | Acceptance criterion |
|---|---|---|---|
| EH-1 | Events | Create draft | Admin can create valid event; invalid input returns 400 |
| EH-2 | Events | Configure seating | Unique seat IDs and prices validated |
| EH-3 | Events | Publish | Only complete inventory becomes visible |
| EH-4 | Events | Browse | Public list paginates |
| EH-5 | Events | Filter | Date/category/venue filters work |
| EH-6 | Events | Details | Missing event returns 404 |
| EH-7 | Auth | Register/login | Cognito issues valid token |
| EH-8 | Auth | Role enforcement | Non-admin receives 403 |
| EH-9 | Seats | Seat map | Snapshot shows availability |
| EH-10 | Seats | Reserve | All selected seats reserved atomically |
| EH-11 | Seats | Conflict | Two buyers cannot acquire same seat |
| EH-12 | Seats | Expiry | Hold expires after 10 minutes |
| EH-13 | Cart | Order summary | Server prices and expiry displayed |
| EH-14 | Cart | Release | Only owner can release |
| EH-15 | Payments | PaymentIntent | Retries reuse intent |
| EH-16 | Payments | Stripe Elements | Test payment works |
| EH-17 | Payments | Webhook | Invalid signature rejected |
| EH-18 | Payments | Finalize | Duplicate webhook does not double issue |
| EH-19 | Payments | Late payment | Expired hold triggers refund reconciliation |
| EH-20 | Tickets | Generate QR/PDF | Paid order creates one ticket per seat |
| EH-21 | Tickets | My tickets | Only owner sees tickets |
| EH-22 | Tickets | Download | Private object via expiring URL |
| EH-23 | Tickets | Validate | Second scan rejected |
| EH-24 | Notifications | Email | SES sends e-ticket attachment |
| EH-25 | Seats | Live updates | Second browser receives changes |
| EH-26 | Admin | Analytics | Sales totals match paid orders |
| EH-27 | Operations | Monitoring | Alarms and DLQ visible |
| EH-28 | Operations | Coverage | Handler coverage >=85% measured |
| EH-29 | Operations | Load test | 50K target recorded; execution approval required |
| EH-30 | Operations | Canary | Versioned deployment with rollback |
