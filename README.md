# Shop API & Nginx Infrastructure

A learning project exploring Kotlin backend development and the infrastructure around a multi-service web application: authentication, asynchronous messaging, real-time updates, distributed caching, and an HTTPS reverse proxy.

## Overview

The project consists of:

- **Shop API** — a Kotlin/Ktor REST API backed by PostgreSQL, deployed as one primary instance and two read-only instances.
- **Auth service** — a separate Kotlin gRPC application with its own PostgreSQL database.
- **Product event generator** — a background worker that generates product changes and publishes events to RabbitMQ.
- **RabbitMQ** — asynchronous product-event delivery, retries, and dead-letter handling.
- **Redis** — a shared cache for product image bytes.
- **Nginx** — the public HTTPS entry point, providing routing, load balancing, proxy caching, and compression.

The goal is not only to implement a REST API, but also to understand how backend services communicate, recover from failures, and operate behind a web server.

## Architecture

```mermaid
flowchart LR
    Client[Browser / API client] --> Nginx[Nginx / HTTPS]
    Nginx --> Primary[Shop API / primary]
    Nginx --> Read1[Shop API / read-only 1]
    Nginx --> Read2[Shop API / read-only 2]

    Primary --> ShopDB[(Shop PostgreSQL)]
    Primary --> Redis[(Redis image cache)]
    Primary --> Auth[gRPC Auth service]
    
    Read1 --> ShopDB[(Shop PostgreSQL)]
    Read1 --> Redis[(Redis image cache)]
    Read1 --> Auth[gRPC Auth service]
    
    Read2 --> ShopDB[(Shop PostgreSQL)]
    Read2 --> Redis[(Redis image cache)]
    Read2 --> Auth[gRPC Auth service]
    
    Auth --> AuthDB[(Auth PostgreSQL)]

    Generator[Product event generator] -->|publish| RabbitMQ[(RabbitMQ)]
    RabbitMQ -->|consume| Primary
    Generator -->|read product data| ShopDB
    Primary -->|SSE / WebSocket events| Client
```

The **primary Shop API instance** consumes RabbitMQ events and applies product updates. Read-only instances serve requests but do not consume those events. Redis is accessible to all three API instances.

## Features

### Shop REST API

- CRUD operations for clients, products, suppliers, and product images.
- PostgreSQL persistence with Exposed and Liquibase migrations.
- Repository pattern, DAO-to-DTO mapping, request validation, and appropriate HTTP status codes.
- Pagination, binary image upload/download, OpenAPI specification, and Swagger UI.
- gRPC integration with the authorization service.
- JWT-based access control for protected endpoints.
- Live product updates over **Server-Sent Events (SSE)** and **WebSockets**.

### Authentication and authorization

- Dedicated `auth-service` with a separate PostgreSQL database.
- gRPC contract defined in `auth-contract/src/main/proto/auth.proto`.
- User registration, authentication, token validation, password change, and password reset.
- JWT signing and validation; passwords stored as salted PBKDF2-HMAC-SHA256 hashes.
- Route authorization marker and middleware-based token validation in Shop API.
- Public authentication routes: `POST /api/v1/register`, `POST /api/v1/auth`, and `POST /api/v1/reset`.
- Public product catalog and image-read routes; protected client/supplier routes and product/image mutations.

### Asynchronous product events with RabbitMQ

The product event generator reads product data and creates change events with unique `eventId` values. It **publishes events to RabbitMQ instead of calling the Shop API over HTTP**. The primary Shop API consumes and processes the messages.

```mermaid
flowchart LR
    Generator[Event generator] -->|persistent publish + confirm| Exchange[product.events exchange]
    Exchange --> Queue[Main queue]
    Queue --> Consumer[Primary API consumer]
    Consumer -->|transactional update + event ID| DB[(PostgreSQL)]
    Consumer -->|successful update| Updates[SSE / WebSocket broadcaster]
    Consumer -->|transient failure| Retry[Delayed retry queues]
    Retry -->|TTL expires| Queue
    Consumer -->|invalid / exhausted retry| DLQ[Dead-letter queue]
```

Reliability mechanisms include:

- Durable exchanges and queues, persistent messages, publisher confirmations, and mandatory routing.
- Manual consumer acknowledgements, with a prefetch limit of one message.
- Delayed retries for transient errors (**5 s, 30 s, and 120 s**), followed by a dead-letter queue when attempts are exhausted.
- Rejection of malformed or invalid events without requeueing; stale, missing-product, and duplicate events are acknowledged without unnecessary retries.
- **Idempotent processing** using `eventId` and a `processed_product_events` table. Product changes and processed-event records are committed in the same PostgreSQL transaction.
- Consumer supervision with reconnection, graceful shutdown, and AMQP resource cleanup.

After a successful database update, the primary instance broadcasts the change to its connected SSE/WebSocket clients. Live notifications are best-effort; they are not stored in a separate transactional outbox.

### Redis distributed image cache

Product image **bytes** are cached in Redis using the **cache-aside** pattern. The cache is shared across the three Shop API instances, while PostgreSQL remains the source of truth.

| Setting | Value |
| --- | --- |
| Redis key | `shop:image:{imageId}` |
| Value | Binary image bytes |
| Default TTL | **600 seconds (10 minutes)** |
| Cache strategy | Cache-aside (read-through at the service layer) |
| Source of truth | PostgreSQL |

**On image retrieval:**

1. For a product-specific image request, look up the current `productId → imageId` association in PostgreSQL first.
2. Look for the image bytes in Redis.
3. On a cache hit, return the cached bytes without retrieving the image bytes from PostgreSQL.
4. On a cache miss, load the bytes from PostgreSQL, cache them with the configured TTL, and return them.

**On image changes:** replacing or deleting an image invalidates its cache entry; assigning a new image to a product invalidates the previous image's entry.

Redis is an **optional optimization**: connections are initialized lazily, and failed cache operations are logged while requests fall back to PostgreSQL. The API can start when Redis is unavailable. Cache invalidation is best-effort, so a failed invalidation may leave a stale value until its TTL expires.

### Nginx and deployment

- HTTPS reverse proxy with a self-signed local TLS certificate.
- URL routing, Swagger publishing, static content, pgAdmin proxying, and an Nginx status page.
- Weighted load balancing for supported GET requests: **2:1:1** across the primary and two read-only Shop API instances.
- Write operations routed to the primary instance.
- HTTP proxy caching for configured cacheable requests, separate from the Redis image cache.
- Gzip compression for text-based content.
- Docker Compose / Podman Compose deployment.

## Technologies

| Area | Technologies |
| --- | --- |
| Backend | Kotlin, Ktor, Kotlin Coroutines, Koin |
| Data | PostgreSQL, Exposed, Liquibase |
| Authentication | gRPC, Protocol Buffers, JWT |
| Messaging | RabbitMQ, AMQP client |
| Distributed cache | Redis, Lettuce |
| Real-time communication | SSE, WebSockets |
| API documentation | OpenAPI, Swagger UI |
| Infrastructure | Nginx, Docker / Podman, OpenSSL, pgAdmin |
| Testing | Kotlin test, MockK, Testcontainers |

## Running locally

### Option A — start the complete stack with Compose

From the repository root, configure the required environment variables (including `AUTH_JWT_SECRET`), then run one of the following:

```bash
# Docker
AUTH_JWT_SECRET=local-secret-local-secret-local-secret docker compose up -d --build

# Or Podman (when podman-compose is installed)
AUTH_JWT_SECRET=local-secret-local-secret-local-secret podman-compose up -d --build
```

The secret above is **only a local development example**; use a different, securely managed value outside local testing.

Compose starts the Shop API instances, auth service, databases, event generator, RabbitMQ, Redis, Nginx, and pgAdmin. The generator needs existing products in the Shop database before it can produce meaningful update events.

For the **personal Podman Compose configuration** used during development:

- Live updates page: `https://localhost:8444/product-updates.html`
- HTTPS uses a self-signed certificate, so your browser or HTTP client may require local trust configuration.

Ports may differ between deployments; consult `compose.yaml` for the actual host port mappings.

Useful commands:

```bash
podman-compose ps
podman-compose logs --tail=100 app
podman-compose logs --tail=100 product-event-generator
podman-compose logs --tail=100 rabbitmq
podman-compose logs --tail=100 redis

# To stop the stack without deleting named volumes:
podman-compose down
```

### Option B — run services from Gradle

Start the required PostgreSQL databases, and run the services separately:

```bash
./gradlew :auth-service:run
./gradlew :shop-api:run
```

If needed, start RabbitMQ and Redis with Compose:

```bash
docker compose up -d rabbitmq redis
```

RabbitMQ event consumption is controlled by `AMQP_CONSUMER_ENABLED` (disabled by default for local runs). If you enable it, configure the RabbitMQ connection and start the event generator separately. Redis can be unavailable without preventing image requests from using PostgreSQL.

When Shop API is running directly on port 8080, Swagger is available at:

```text
http://localhost:8080/swagger
```

### Try the API

Register a user:

```bash
curl -X POST http://localhost:8080/api/v1/register \
  -H 'Content-Type: application/json' \
  -d '{"email":"example@gmail.com","firstName":"John","lastName":"Doe","phone":"+79991234567","password":"secretPassword123!"}'
```

Authenticate:

```bash
curl -X POST http://localhost:8080/api/v1/auth \
  -H 'Content-Type: application/json' \
  -d '{"email":"example@gmail.com","password":"secretPassword123!"}'
```

Access a protected endpoint:

```bash
curl http://localhost:8080/api/v1/clients \
  -H 'Authorization: Bearer <TOKEN>'
```

Read the public product catalog:

```bash
curl http://localhost:8080/api/v1/products/available
```

For the Compose deployment, use its configured HTTPS host and port instead of `http://localhost:8080`.

## Tests and verification

Run the test suite from the repository root:

```bash
./gradlew test
```

The project includes tests for product-event serialization, RabbitMQ consumer retry/acknowledgement behavior, broker queue topology, consumer shutdown/restart, image-cache hits and misses, invalidation, Redis TTL, and fallback to PostgreSQL when Redis is unavailable. Tests using Testcontainers require an available container runtime.

To inspect the image cache in the personal Podman stack, request an existing image through the API and then run:

```bash
podman exec shopapi-personal_redis_1 redis-cli --scan --pattern 'shop:image:*'

# Replace IMAGE_ID with the returned UUID:
podman exec shopapi-personal_redis_1 redis-cli TTL 'shop:image:IMAGE_ID'
```

A newly cached image should have a TTL near **600 seconds**; repeated reads should register Redis cache hits. To test fallback, stop Redis temporarily and confirm the same image still loads from PostgreSQL, then start Redis again.

## What I learned

This project provided hands-on experience with:

- REST API design, documentation, validation, and layered architecture.
- gRPC service boundaries, JWT authentication, and secure password storage.
- Nginx routing, HTTPS, load balancing, and proxy caching.
- **Message delivery guarantees:** publisher confirms, acknowledgements, retries, dead-letter queues, and idempotent database updates.
- **Real-time delivery** through SSE and WebSockets.
- **Distributed caching:** cache-aside, TTL, invalidation, cache misses, and graceful degradation when Redis is unavailable.
- Integration testing against real PostgreSQL, RabbitMQ, and Redis instances with Testcontainers.
- Operating and debugging multi-container applications with Docker and Podman.

## Project purpose

Created as part of a backend development curriculum, this project gradually evolved from a REST API and Nginx configuration exercise into a small distributed backend system. It demonstrates how authentication, messaging, caching, real-time updates, and deployment infrastructure fit together—and how the application behaves when individual dependencies fail.