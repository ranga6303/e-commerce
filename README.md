# Minimal E-Commerce Service

Production-oriented Spring Modulith modular monolith for an INR-paise e-commerce flow. It uses Java 21, Spring Boot 3.4, MySQL 8.4, Redis 7.4, Flyway, JWT/BCrypt authentication, and a Razorpay sandbox adapter.

## Architecture

```mermaid
flowchart LR
    Client[Customer / API Client] --> Security[JWT + rate limits]
    Security --> Customer[customer]
    Security --> Catalog[catalog]
    Security --> Cart[cart]
    Security --> Order[order]
    Order --> CartAPI[cart api]
    Order --> CatalogAPI[catalog api]
    Order --> Razorpay[integration.razorpay]
    Razorpay --> Gateway[Razorpay Sandbox]
    Order --> MySQL[(MySQL 8.4)]
    Catalog --> MySQL
    Cart --> MySQL
    Catalog --> Redis[(Redis 7.4)]
    Order -. OrderPaidEvent / outbox .-> Cart
    MySQL -. Flyway + event_publication .-> Order
```

The modules communicate through named public `api` interfaces or the `OrderPaidEvent`; internal classes are not cross-imported. Product catalog, order history, stock, and carts are persisted in MySQL. Redis is used for product caching and rate limiting.

## Enforced business invariants

1. Order totals are calculated from live MySQL product prices, never client-supplied amounts.
2. Razorpay webhook amounts must exactly match the persisted payment amount.
3. Stock reservation is an atomic conditional SQL update, so stock never becomes negative.
4. Order status changes are guarded domain transitions without a public status setter.
5. Razorpay signatures use the exact raw request bytes and constant-time HMAC comparison.
6. Checkout checks `(customer_id, idempotency_key)` before stock reservation or gateway calls.
7. Webhooks lock the payment row, deduplicate event IDs/captured payments, and publish `OrderPaidEvent` in the transaction outbox.

## Local Docker quickstart

Requirements: Docker, Docker Compose v2, and Java 21 for running tests locally.

```bash
cp .env.example .env
# Edit .env with Razorpay sandbox values and a random JWT_SECRET.
docker compose --env-file .env -f deploy/docker/docker-compose.yml up --build
```

The API is available at `http://localhost:8080`; MySQL is on `localhost:3306` and Redis on `localhost:6379`. Add observability services with:

```bash
docker compose --env-file .env -f deploy/docker/docker-compose.yml --profile observability up --build
```

Run the complete verification gate:

```bash
./mvnw verify
```

Tests use the locally cached `mysql:8.4` and `redis:7.4-alpine` images through singleton Testcontainers.

## API summary

| Method | Endpoint | Auth | Purpose |
|---|---|---|---|
| POST | `/api/v1/auth/register` | Public | Register and receive JWT |
| POST | `/api/v1/auth/login` | Public | Authenticate and receive JWT |
| GET | `/api/v1/products?cursor=&limit=` | Public | Active products with cursor pagination |
| GET | `/api/v1/products/{id}` | Public | Active product details |
| GET | `/api/v1/cart` | JWT | Read current cart |
| POST | `/api/v1/cart/items` | JWT | Add/increase a cart item |
| DELETE | `/api/v1/cart/items/{productId}` | JWT | Remove a cart item |
| POST | `/api/v1/checkout` | JWT + `Idempotency-Key` | Reserve stock and create payment order |
| GET | `/api/v1/orders?cursor=&limit=` | JWT | Cursor-paginated order history |
| POST | `/api/v1/webhooks/razorpay` | HMAC headers | Capture verified Razorpay events |
| GET | `/actuator/health` | Public | Health status |
| GET | `/actuator/prometheus` | Public | Prometheus metrics |

Errors use RFC 7807 `ProblemDetail`. Stock conflicts return HTTP 409 with code `INSUFFICIENT_STOCK`; upstream Razorpay failures return HTTP 502 after compensation.

## Production notes

Secrets are supplied through environment variables and are never committed. Product creation, price edits, stock refills, shipping transitions, and other administrative operations are intentionally performed through controlled SQL rather than an admin UI. Webhook delivery should target `/api/v1/webhooks/razorpay` through a secure public tunnel only in sandbox testing.
