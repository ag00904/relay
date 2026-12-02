# Relay

[![CI](https://github.com/ag00904/relay/actions/workflows/ci.yml/badge.svg)](https://github.com/ag00904/relay/actions/workflows/ci.yml)

A reliable webhook delivery service in **Java 21 + Spring Boot 3 + PostgreSQL**.
Producers publish events once; Relay delivers them to every subscribed endpoint, signs each request, retries failures with exponential backoff, and keeps a full audit trail. It needs no message broker: PostgreSQL itself is the job queue.

Load-test numbers are measured on every push: see [`load-test/RESULTS.md`](load-test/RESULTS.md).

## How it works

```mermaid
flowchart LR
    P[Producer] -- "POST /api/v1/events<br/>Idempotency-Key" --> API[REST API]
    API -- "1 transaction:<br/>insert event + one delivery per subscriber" --> DB[(PostgreSQL<br/>delivery = job queue)]
    W1[Worker A] -- "claim batch<br/>FOR UPDATE SKIP LOCKED" --> DB
    W2[Worker B] -- "claim batch<br/>FOR UPDATE SKIP LOCKED" --> DB
    W1 -- "signed POST" --> E1[Subscriber]
    W2 -- "signed POST" --> E2[Subscriber]
```

1. **Publish.** `POST /api/v1/events` stores the event and creates one `PENDING` delivery per subscribed endpoint, in a single transaction. Sending the same `Idempotency-Key` again returns the original event and queues nothing, so producers can retry safely.
2. **Claim.** Workers poll with one SQL statement that selects due rows `FOR UPDATE SKIP LOCKED`, marks them `IN_FLIGHT` with a lease (expiry time + random token) and returns them. Concurrent workers, on one instance or many, never take the same row.
3. **Send.** Each delivery is POSTed on a virtual thread with an HMAC-SHA256 signature header (`Relay-Signature: t=...,v1=...`) so receivers can verify the sender and reject replays.
4. **Record.** Success marks the row `DELIVERED`. Failure schedules a retry after `base × 2^(attempt−1)` with ±20% jitter, until `max-attempts`, then `DEAD`. Every attempt is logged in `delivery_attempt`.
5. **Recover.** If a worker crashes, its lease expires and another worker picks the row up. Every write checks the lease token, so a slow worker whose lease ran out cannot overwrite a newer result.

## Design decisions

| Decision | Why |
|---|---|
| PostgreSQL as the queue instead of Kafka/RabbitMQ | Events and deliveries are written in the same transaction as the publish, so nothing is lost between "saved" and "queued". One less system to run. |
| `FOR UPDATE SKIP LOCKED` | Workers don't block each other; throughput scales with worker count. |
| Leases with fencing tokens | Crash recovery without double-writing results. |
| Partial indexes on due/in-flight rows | Polling stays fast as millions of delivered rows accumulate. |
| Exponential backoff with jitter | A failing receiver gets breathing room, and retries don't arrive in synchronized bursts. |
| Virtual threads | Thousands of slow HTTP calls in flight without a large thread pool. |

## API

```bash
# Register an endpoint (the secret is returned once)
curl -X POST localhost:8080/api/v1/endpoints -H 'Content-Type: application/json' \
  -d '{"url":"https://example.com/hooks","eventTypes":["order.created"]}'

# Publish an event
curl -X POST localhost:8080/api/v1/events -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: order-1042' \
  -d '{"type":"order.created","payload":{"orderId":1042,"amount":1499}}'
```

| Method | Path | Description |
|---|---|---|
| POST | `/api/v1/endpoints` | Register a subscriber (`eventTypes` may include `*`) |
| GET | `/api/v1/endpoints` | List subscribers |
| PATCH | `/api/v1/endpoints/{id}` | Pause or resume (`{"active": false}`) |
| POST | `/api/v1/events` | Publish an event (optional `Idempotency-Key` header) |
| GET | `/api/v1/events/{id}/deliveries` | Delivery status per subscriber |
| GET | `/api/v1/deliveries/{id}` | One delivery with every attempt |
| POST | `/api/v1/deliveries/{id}/replay` | Re-queue a `DELIVERED` or `DEAD` delivery |
| GET | `/api/v1/stats` | Queue size by status |
| GET | `/actuator/prometheus` | Metrics: deliveries by outcome, HTTP latency |

## Verifying a webhook (receiver side)

```java
boolean valid = Signatures.verify(secret, request.getHeader("Relay-Signature"), rawBody);
```

## Run locally

```bash
docker compose up --build        # Relay on :8080 with PostgreSQL
mvn verify                       # tests (needs Docker for Testcontainers)
```

## Tests

- **Integration tests** against a real PostgreSQL (Testcontainers): signed delivery, retries until the receiver recovers, dead-lettering and replay, idempotent publishing, validation.
- **Concurrency test:** 8 pollers drain 1,000 deliveries from the same queue at once; every webhook is sent exactly once.
- **Unit tests:** backoff maths and signature verification.
- **Load test:** k6 runs in CI against a fresh instance and writes [`load-test/RESULTS.md`](load-test/RESULTS.md).

## Configuration

| Property | Default | |
|---|---|---|
| `relay.worker.poll-interval-ms` | 200 | Time between polls when the queue is empty |
| `relay.worker.batch-size` | 100 | Deliveries claimed per poll |
| `relay.worker.concurrency` | 4 | Claim loops running in parallel |
| `relay.worker.lease-seconds` | 60 | How long a claim is held before another worker may take it |
| `relay.retry.max-attempts` | 8 | Attempts before a delivery is `DEAD` |
| `relay.retry.base-delay-ms` | 2000 | First retry delay; doubles each attempt |
| `relay.retry.max-delay-ms` | 3600000 | Cap on the retry delay |
