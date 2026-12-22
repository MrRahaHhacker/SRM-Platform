# SRM ERP Backend — Java 21, Spring Boot 3.4 & PostgreSQL 16

This `/backend` directory contains the production-grade Java Spring Boot + PostgreSQL backend implementing the exact REST API contract used by the Angular 21 SRM frontend.

## Run in GitHub Codespaces

1. Open the repository on GitHub → click **Code** → **Codespaces** → **Create codespace on main**.
2. Wait for the devcontainer to finish setting up **Java 21, Maven, Node 22, and Docker** (ports `3000`, `8080`, `5432` auto-forward).
3. Run the bootstrap script in the Codespaces terminal (auto-generates random `DB_PASSWORD` & `SRM_JWT_SECRET` in `backend/.env` and starts PostgreSQL 16):
   ```bash
   ./.devcontainer/start-codespace.sh
   ```
4. Start the **Java Spring Boot API** in Terminal 1:
   ```bash
   cd backend && set -a && source .env && set +a && mvn spring-boot:run -Dspring-boot.run.profiles=dev
   ```
5. Start the **Angular UI** (proxied to Spring Boot `:8080`) in Terminal 2:
   ```bash
   npx ng serve --port=3000 --host=0.0.0.0 --proxy-config proxy.conf.json
   ```
6. Create your first `SUPER_ADMIN` account once via `POST http://localhost:8080/api/v1/auth/bootstrap-admin`.

## Quick Start (Docker Compose)

1. Copy environment template and set strong credentials:
   ```bash
   cd backend
   cp .env.example .env
   # Generate a strong JWT secret:
   openssl rand -base64 48
   ```
2. Start PostgreSQL 16 and the Spring Boot API:
   ```bash
   docker compose up --build
   ```
3. Bootstrap the first `SUPER_ADMIN` user (one-time endpoint; locks automatically after creation):
   ```bash
   curl -X POST http://localhost:8080/api/v1/auth/bootstrap-admin \
     -H "Content-Type: application/json" \
     -d '{"email":"admin@company.com","password":"ChangeMeStrong!2026","fullName":"Platform Super Admin"}'
   ```
   *(Or set `SRM_BOOTSTRAP_ADMIN_EMAIL` + `SRM_BOOTSTRAP_ADMIN_PASSWORD` in `.env`.)*

## Local Run (Without Docker for App)

- Start PostgreSQL 16 and create database `srm_erp`.
- Export `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, and `SRM_JWT_SECRET`.
- Run:
  ```bash
  mvn spring-boot:run -Dspring-boot.run.profiles=dev
  ```
- Flyway automatically executes `V1__initial_schema.sql` and `V2__audit_immutability_and_roles.sql`.
- Swagger UI (dev only): `http://localhost:8080/swagger-ui.html`

## Connecting the Angular Frontend

When running both locally, add a proxy file or point `/api/v1` requests to `http://localhost:8080` and add your frontend URL to `SRM_CORS_ALLOWED_ORIGINS`.

## Security & ERP Safeguards Included

- **Stateless JWT + Instant Revocation**: Short-lived access tokens (`JJWT 0.12.6`) verified against live PostgreSQL `account_status` and `token_version`. Logout, password resets, role changes, and suspensions invalidate active tokens immediately.
- **Refresh Token Rotation & Reuse Detection**: Opaque refresh tokens stored only as SHA-256 hashes in `refresh_tokens` with family-level revocation if a revoked token is replayed.
- **Brute-Force Protection**: Sliding-window per-IP rate limiting (`LoginRateLimitFilter`) + DB account lockout (`failed_login_attempts`, `locked_until`).
- **RBAC + Tenant Isolation + SoD**: 7 roles enforced via Spring Security `@PreAuthorize`, supplier users isolated strictly to their own `supplier_id`, and Segregation of Duties enforced in **both** service code and a PostgreSQL trigger (`trg_approval_tasks_sod`).
- **Immutable Audit Log**: `audit_events` written in `REQUIRES_NEW` transactions (so denied/failed attempts persist even on rollbacks) and protected by a PostgreSQL trigger (`trg_audit_events_no_update`) blocking `UPDATE`/`DELETE`.
- **Safe File Handling**: Magic-byte validation (PDF/PNG/JPEG), SHA-256 integrity checksums, UUID storage keys, normalized directory confinement checks, and `Content-Disposition: attachment` + `X-Content-Type-Options: nosniff`.
- **Financial Precision & Concurrency**: All prices and landed costs use `NUMERIC(19,4)` / `BigDecimal` computed server-side; optimistic locking (`@Version`) prevents lost updates; partial unique index enforces a single active award per RFQ.
- **Transactional Outbox + Idempotency**: Reliable `outbox_events` relay with exponential backoff, dead-letter queue, and HTTPS allowlist validation before outbound SAP calls.
- **Hardened Container & Prod Profile**: Multi-stage non-root Alpine Docker image, HikariCP pool, graceful shutdown, Swagger disabled in `prod`, strict CORS allowlist (never `*`).

## Next Enterprise Improvements Roadmap

1. **SSO / OIDC + MFA (TOTP)**: Integrate Keycloak / Azure AD / Okta with RS256 JWKS verification and mandatory MFA for `SUPER_ADMIN`, `SRM_ADMIN`, and `PROCUREMENT_APPROVER`.
2. **Distributed Rate Limiting & Caching**: Replace the in-memory `LoginRateLimitFilter` map with Redis (Bucket4j) for multi-instance Kubernetes deployments.
3. **Object Storage (S3 / GCS / MinIO)**: Move `DocumentStorageService` to encrypted object storage with short-lived pre-signed download URLs and async antivirus scanning (ClamAV).
4. **PostgreSQL Row-Level Security (RLS)**: Add DB-level RLS policies on supplier-owned tables as defense-in-depth behind Spring Security checks.
5. **SAP S/4HANA Event Streaming**: Wire `OutboxProcessor` to Apache Kafka / Debezium CDC or SAP Integration Suite with mutual TLS (mTLS) and circuit breakers (Resilience4j).
6. **Observability**: Add OpenTelemetry tracing, Prometheus + Grafana dashboards, and centralized JSON logging (Logstash encoder) with PII masking.
7. **Complete Remaining Sub-Endpoints**: Mirror `PUT /rfqs/{id}`, `extend-deadline`, `close`, `invitations/respond`, `GET /rfqs/{id}/quotations`, technical/commercial evaluation, withdraw, negotiation rounds, `POST /rfqs/{id}/award`, and `POST /awards/{id}/cancel` following the exact `JdbcClient` + `REQUIRES_NEW` audit pattern in `SourcingController` and `ApprovalSapController`.
