# API contracts (planned)
Only GET /health implemented in CP1.

| Method | Path | Access | Contract |
|---|---|---|---|
| GET | /health | public | health |
| GET | /events | public | filter date/category/venue, cursor |
| GET | /events/{id} | public | event details |
| POST | /admin/events | admin | create draft event |
| PUT | /admin/events/{id}/seats | admin | configure inventory |
| POST | /admin/events/{id}/publish | admin | publish complete inventory |
| GET | /events/{id}/seats | public | availability snapshot |
| POST | /orders | customer | reserve seatIds, eventId; Idempotency-Key |
| GET | /orders/{id} | owner | order and expiry |
| DELETE | /orders/{id}/reservation | owner | release hold |
| POST | /orders/{id}/payment | owner | create/reuse PaymentIntent |
| POST | /webhooks/stripe | signed | raw signed payload |
| GET | /tickets | customer | owned tickets |
| GET | /tickets/{id}/download | owner | presigned URL |
| POST | /staff/tickets/validate | staff | QR token, atomic check-in |
| GET | /admin/events/{id}/analytics | admin | sales summary |

Errors: {"error":"CODE","message":"safe message"}; 400 invalid, 401 unauthenticated, 403 forbidden, 404 missing, 409 seat conflict, 410 expired, 429 throttled. Collections: items and nextToken. WebSocket subscribe(eventId), unsubscribe, seat.changed(eventId, seatId, status, version); reconnect refetch. All timestamps UTC ISO-8601 externally.
