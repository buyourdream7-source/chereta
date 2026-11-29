# Chereta: Spring Boot + PostgreSQL

The Chereta auction backend rebuilt in Java 21 / Spring Boot 3.5 with PostgreSQL. The website in
`src/main/resources/static` is the original, **unchanged**: every `/api/*` route, JSON field, error code, cookie (`cs`),
CSRF header (`X-Requested-With: chereta`) and the `/api/events` live stream behave as before.

## Run it

```bash
# 1. Postgres + app together (easiest)
docker compose up --build            # http://localhost:3000  (admin console: /admin)

# 2. or locally
createdb chereta                      # user chereta / password chereta, or set the variables below
ADMIN_PASSWORD='choose-one' COOKIE_SECURE=0 mvn spring-boot:run

# 3. quick end-to-end check against a running server
ADMIN_PASSWORD='choose-one' ./scripts/smoke.sh
```

On first start an administrator is created (`ADMIN_USERNAME`, default `admin`). If `ADMIN_PASSWORD` is not set, a random
password is printed once in the log and must be changed at first sign-in.

| Variable | Meaning | Default |
|---|---|---|
| `DATABASE_URL` | `postgres://user:pass@host:5432/db` (Railway/Render style) **or** `jdbc:postgresql://host:5432/db` | `jdbc:postgresql://localhost:5432/chereta` |
| `DB_USER` / `DB_PASSWORD` | only used with a `jdbc:` URL (or no URL) | `chereta` / `chereta` |
| `DB_POOL` | connection pool size | `10` |
| `PORT` | HTTP port | `3000` |
| `COOKIE_SECURE` | `1` behind HTTPS: Secure cookie + HSTS | `0` (Docker image sets `1`) |
| `ADMIN_USERNAME`, `ADMIN_PASSWORD` | first administrator | `admin`, random |

The schema is created and versioned by Flyway (`src/main/resources/db/migration`). Change it only by adding `V2__...sql` files.

## Layout

```
core/      ApiException(+handler), Db (JdbcTemplate helper), Validate (same rules/codes as before), TimeSource
config/    DataSourceConfig, SecurityFilter (headers, CSRF header, size cap), WebConfig (/admin)
service/   AuctionService (bidding, closing, winners, forfeits, bans), StateService (/api/state), Auth (sessions),
           PasswordService, RateLimiter, Realtime (SSE), SettingsService, AuditService, Bootstrap
web/       AuthController, PublicController, LotController, BranchController, AdminController
```

## What changed on purpose

* **Concurrency.** SQLite's single writer is replaced by row locks (`SELECT ... FOR UPDATE`) on the lot or order being changed, so bids,
  closing and payment defaults are safe with several app instances. Lots are closed by a 10-second scheduler and on page loads, as before.
* **Passwords** use PBKDF2-HMAC-SHA256 (600k iterations, JDK built-in) instead of scrypt.
  **Existing Node accounts cannot sign in after a data move**; there is no data import. Start fresh, or ask for an importer with legacy-hash support.
* A document reference can be used by only one live entry, now enforced by a database index (was a check-then-insert).
* Settings, branch and user updates are validated first and then applied in one transaction (a bad field no longer leaves earlier fields applied).
* Realtime signals are sent after the transaction commits; a heartbeat keeps idle connections alive.
* Expired sessions are purged hourly.

## Known limits (same as before)

* Rate limiting and live-update broadcast are per instance (in memory). Running more than one instance works for data
  correctness, but a browser only hears about changes made on the instance it is connected to until it next reloads state.
  Postgres `LISTEN/NOTIFY` or Redis would fix this if you scale out.
* All other items in `GOV-READINESS.md` still apply.
