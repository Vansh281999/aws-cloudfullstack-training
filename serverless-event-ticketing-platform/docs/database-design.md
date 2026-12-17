# DynamoDB design (proposed)
| Table | PK | SK | Indexes / attributes |
|---|---|---|---|
| events | eventId | — | category/startAt, venue/startAt, status/startAt GSIs; title, currency |
| seats | eventId | seatId | section, row, number, priceMinor, status, reservationId, expiresAt, version |
| orders | orderId | — | ownerId/createdAt, status/expiresAt GSIs; eventId, seatIds, amountMinor, currency, paymentIntentId |
| tickets | ticketId | — | ownerId/createdAt, orderId/ticketId GSIs; seatId, tokenHash, objectKey, usedAt |
| operations | operationId | — | idempotency, outbox, webhook event and QR hash lookup records; TTL only for disposable records |
| connections | connectionId | — | eventId/connectionId GSI; ownerId, expiry |
On-demand billing. Never TTL-delete seat inventory. Expiry uses scheduled conditional release; TTL is asynchronous. Use validated opaque cursors scoped to filters and owner; do not expose internal index attributes. Event creation must not publish until seat inventory complete. GSI eventual consistency is acceptable for discovery, not final reservation.
