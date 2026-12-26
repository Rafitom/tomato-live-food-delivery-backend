# Tomato Live — Order Dispatch & Live Tracking Backend

A single-deployable Java 21 / Spring Boot backend implementing the Tomato Live assignment APIs. It uses PostgreSQL as the durable store and a **database-backed dispatch queue** so the application runs on a Windows development machine without Docker, Redis, or RabbitMQ. The dispatch worker runs asynchronously on a scheduled worker thread and claims queued jobs in short transactions.

## Implemented assignment features

- Customer registration/login and JWT authentication; roles: CUSTOMER, RESTAURANT, RIDER, ADMIN.
- Idempotent order creation using `Idempotency-Key`.
- Order state machine: `PLACED → ACCEPTED → READY → PICKED_UP → DELIVERED`, with cancellation allowed before pickup.
- Durable dispatch queue; nearest eligible rider search using Haversine distance and configurable radius.
- 30-second rider offers, offer expiry/retry, rider capacity checks, rider offline detection after 60 seconds.
- Rider location ping endpoint and persisted location history.
- Live order updates using Server-Sent Events (SSE).
- ETA field in order response (a conservative status-based estimate; not a traffic-aware routing ETA).
- Payment webhook HMAC-SHA256 verification, timestamp tolerance, amount validation and idempotent event IDs.
- Support endpoint reads actual order state from the database and classifies common delay stages; it never fabricates an order status.
- Evaluation actor hook, disabled by default.
- OpenAPI / Swagger UI at `/docs`; OpenAPI JSON at `/v3/api-docs`.

## Requirements

- JDK 21
- Spring Tool Suite (STS) / Eclipse with Maven support
- PostgreSQL 16 for deployment (or MySQL 8.x for local development)

Redis, RabbitMQ and Docker are **not required** for this version. The durable MySQL dispatch queue provides asynchronous queued dispatch. For a production high-throughput deployment, replace/partition the database queue with RabbitMQ/Kafka and move rider geo-search to Redis GEO or PostGIS.

## Run on Windows with STS

1. Extract the ZIP.
2. In STS choose **File → Import → Maven → Existing Maven Projects**.
3. Browse to the extracted `tomato-live-backend` folder and select `pom.xml`.
4. In Create a PostgreSQL database named `tomato_live` for local development.

5. Set `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` for your local PostgreSQL instance.
6. Right-click project → **Maven → Update Project** → check **Force Update** → OK.
7. Run `TomatoLiveApplication.java` → **Run As → Spring Boot App**.
8. Verify:
   - `http://localhost:8080/api/health`
   - `http://localhost:8080/docs`

Hibernate creates/updates the tables automatically (`ddl-auto=update`). Do not use `create` or `create-drop` for this project.

## Important environment settings

| Variable | Default | Purpose |
|---|---|---|
| `DB_URL` | local PostgreSQL `tomato_live` | JDBC URL |
| `DB_USERNAME` | `postgres` | PostgreSQL username |
| `DB_PASSWORD` | `postgres` | PostgreSQL password |
| `JWT_SECRET` | local development placeholder | Use a random secret of at least 32 bytes in deployment |
| `EVAL_ENABLED` | `false` | Enable `/api/eval/actors` only for evaluation |
| `PAYMENT_WEBHOOK_SECRET` | `whsec_aiopen_r2_test` | Required assignment webhook secret |
| `PORT` | `8080` | HTTP port |

Before deployment, set `JWT_SECRET` to a strong random secret and set `EVAL_ENABLED=true` only in the evaluation environment. The webhook secret default matches the assignment's required test secret; use a secret manager for production.

## Authentication

### Register a customer

`POST /api/auth/register`

```json
{"email":"customer@example.com","password":"StrongPass123","name":"Rafi"}
```

### Login

`POST /api/auth/login`

```json
{"email":"customer@example.com","password":"StrongPass123"}
```

Use the returned token as:

`Authorization: Bearer <token>`

Registration creates a CUSTOMER. Restaurant and rider accounts are provisioned by an administrator or the evaluation hook.

## Assignment API reference

### Create an order

`POST /api/orders`

Headers:
- `Authorization: Bearer <customer-token>`
- `Idempotency-Key: unique-client-generated-key`

Body:
```json
{"restaurantId":"<restaurant-uuid>","total":249.50}
```

Repeated requests with the same idempotency key return the existing order.

### Read an order

`GET /api/orders/{id}`

### Change order status

`POST /api/orders/{id}/status`

Requires RESTAURANT or ADMIN token.

```json
{"status":"READY"}
```

Valid transitions:
- PLACED → ACCEPTED or CANCELLED
- ACCEPTED → READY or CANCELLED
- READY → PICKED_UP or CANCELLED
- PICKED_UP → DELIVERED

Rider offer acceptance changes PLACED → ACCEPTED and attaches the rider. Restaurant/admin can then advance the remaining lifecycle.

### Rider location ping

`POST /api/riders/{id}/location`

Requires RIDER or ADMIN token.

```json
{"lat":17.4065,"lng":78.4772}
```

Send pings approximately every five seconds. A rider with no ping for more than 60 seconds is marked offline by the dispatch worker.

### Rider offers

`GET /api/riders/{id}/offers`

Requires RIDER or ADMIN token.

Response:
```json
{"offers":[{"offer_id":"...","order_id":"...","expires_at":"..."}]}
```

### Accept an offer

`POST /api/riders/{id}/offers/{offerId}/accept`

Requires RIDER or ADMIN token. Acceptance is protected by pessimistic database locks, order-state checks, rider-capacity checks and offer expiry validation.

### Live tracking

`GET /api/orders/{id}/track`

Requires authentication. Uses Server-Sent Events (`text/event-stream`). Listen for `order-update` events. Example with browser EventSource (send a bearer token using a fetch-based SSE client or an authenticated proxy; native EventSource does not support custom Authorization headers).

### Payment webhook

`POST /api/payments/webhook`

Header:
`X-Signature: t=<unix-seconds>,v1=<hex-hmac>`

Signature input:
`HMAC_SHA256(secret, "<t>.<exact-raw-request-body>")`

Webhook secret:
`whsec_aiopen_r2_test`

Example payload:
```json
{"id":"evt_123","type":"payment.succeeded","data":{"order_id":"<order-uuid>","amount":249.50}}
```

The handler checks signature, five-minute timestamp tolerance, event ID idempotency and order amount.

### AI support

`POST /api/support/ask (`/api/support/chat` is also accepted)`

```json
{"orderId":"<order-uuid>","question":"Why is my order late?"}
```

The support service invokes a database-backed order lookup tool and builds its response from the retrieved order state. Delay labels include restaurant confirmation, preparation, rider pickup and delivery delay. It does not claim a status not present in the database.

### Evaluation actors

Enable with `EVAL_ENABLED=true`, then call:

`POST /api/eval/actors`

```json
{"riders":5,"restaurants":2,"customers":3,"near":{"lat":17.4065,"lng":78.4772},"rider_capacity":2}
```

Returns rider, restaurant and customer actor arrays containing IDs, emails and JWT tokens. This endpoint is intentionally disabled by default and should never be exposed publicly in production.

## Notes and production hardening

- MySQL indexes cover user email, rider availability/location, order status/customer/rider, dispatch queue status, offers and location history.
- The order idempotency key is globally unique. For multi-tenant production, scope it to customer ID.
- The dispatch worker is a database-backed queue suitable for the assignment and a single application instance. For multiple worker instances, add a database-specific `SKIP LOCKED` claim query and retry/dead-letter policy, or move to a broker.
- Rider proximity search currently filters live riders in application memory. For a city-scale production deployment, use Redis GEO or PostGIS spatial indexes.
- SSE client subscriptions are in-memory; reconnecting clients should call `GET /api/orders/{id}` for the latest snapshot.
- The ETA is a simple placeholder, not a map/traffic prediction. Integrate a routing provider for production ETA.
- The support module is a grounded tool-driven support workflow, not an LLM integration. It guarantees that displayed order status comes from the database; connect a model provider separately if the evaluator requires natural-language model inference.
- The webhook currently validates and records successful payment events but does not maintain a separate payment ledger or refund workflow.
- Run automated tests with `mvn test`.

## Suggested evaluation sequence

1. Enable evaluation actors.
2. Create one or more actors with `/api/eval/actors`.
3. Use a customer token to create an order.
4. Send rider location pings.
5. Check rider offers and accept one before 30 seconds.
6. Change order status through READY, PICKED_UP and DELIVERED.
7. Open the SSE tracking endpoint and verify status events.
8. Generate a webhook signature using the exact raw JSON body and submit the payment event.
9. Query the support endpoint and verify the returned status matches the order API.
