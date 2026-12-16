# EPIC-01 local setup

Prerequisites: Java 21, Maven 3.9+, Docker (local database and Testcontainers).

## 1. Build and run all backend tests

From `sp3-platform-service/`:

    mvn verify

- Unit tests (`*Test`): lifecycle policy, list-query validation.
- Integration tests (`*IT`): `TenantSchemaMigrationIT` (migrations) and `TenantApiIT` (full API, security, audit).
  Both start a throwaway PostgreSQL 16 container and generate their own credentials.

Please send me the surefire/failsafe report output (or the failing test names) so I can fix any defects.

### Without Docker (local PostgreSQL 16 instead)

If Docker is not available, point the integration tests at a PostgreSQL 16 server on your machine. The user must be allowed to
create databases and roles (a superuser such as `postgres` is simplest). Each test class creates its own throwaway database and
role (`sp3_it_*`) and drops them when the run ends; nothing else on the server is touched. Use a development server, not a shared one.

PowerShell:

    $env:SP3_TEST_PG_URL="jdbc:postgresql://localhost:5432/postgres"
    $env:SP3_TEST_PG_USER="postgres"
    $env:SP3_TEST_PG_PASSWORD="<your local password>"
    mvn verify

bash:

    export SP3_TEST_PG_URL=jdbc:postgresql://localhost:5432/postgres SP3_TEST_PG_USER=postgres SP3_TEST_PG_PASSWORD=...
    mvn verify

Without these variables and without Docker the integration tests fail immediately with a message saying so.

## 1b. Build and test the Angular UI

Prerequisites: Node 22.12+ (or 20.19+ / 24) and npm. From `sp3-admin-ui/`:

    npm install         # required first; without it "ng is not recognized" (node_modules does not exist yet)
    npm run build
    npm test            # Vitest, single run
    npm start           # dev server on http://localhost:4200, proxies /api to http://localhost:8080

The UI shows "Sign-in required" on every screen until EPIC-02 provides authentication (by design).
Please send me the first errors from `npm install`, `npm run build` and `npm test`; none of them could be run when this was written.
If the config files do not match your Angular CLI, see "Verification status" in `EPIC-01-admin-ui.md` for the fallback.

## 2. Start the local development database

From `sp3-deployment/local/`:

    cp .env.example .env      # fill in three local-only passwords
    docker compose up -d

Creates database `SP3AIFoundry` and roles `sp3_migrator` (Flyway) and `sp3_app` (runtime). `.env` is git-ignored.

## 2b. Native PostgreSQL instead of Docker

Use a dedicated database, never one that belongs to another application (Flyway keeps its own `flyway_schema_history` table in it).
Run the setup script once as a superuser (PowerShell shown; it can be re-run safely):

    psql -U postgres -v migrator_pw="<choose one>" -v app_pw="<choose one>" -f sp3-deployment/local/native-postgres-setup.sql

This uses database `SP3AIFoundry` (created if missing; quote it in SQL because of the capital letters), role `sp3_migrator` (owns the schema, used by Flyway) and role `sp3_app` (runtime, least privilege).
Migration V5 fails with `role "sp3_app" does not exist` if the runtime role was not created first.

## 3. Run the service locally

With the `local` profile only the two passwords are needed; the database URL (`SP3AIFoundry` on localhost) and the role names
(`sp3_app`, `sp3_migrator`) are non-secret defaults in `application-local.properties`. `application.properties` itself has no defaults, and credentials
must never be written into either file.

PowerShell:

    $env:SP3_DB_PASSWORD="<app_pw>"
    $env:SP3_MIGRATOR_PASSWORD="<migrator_pw>"
    mvn spring-boot:run "-Dspring-boot.run.profiles=local"

bash:

    export SP3_DB_PASSWORD=... SP3_MIGRATOR_PASSWORD=...
    mvn spring-boot:run -Dspring-boot.run.profiles=local

To use another server or role names, also set `SP3_DB_URL`, `SP3_DB_USER`, `SP3_MIGRATOR_USER` (and optionally `SP3_FLYWAY_URL`).

Runtime and migrator users must be different roles; using one owner account for both removes the least-privilege protection the tests verify.

The service starts, migrates the schema and serves API docs at `/swagger-ui.html` (local profile only).
Until EPIC-02 provides an identity provider, every `/api/v1/**` call returns 401 by design.

## EPIC-02: sign-in key and first administrator (local development)

1. Create a signing key **outside the repository** (OpenSSL 3, for example from Git for Windows: `C:\Program Files\Git\usr\bin\openssl.exe`):
   `openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out C:\sp3-secrets\sp3-jwt-private.pem`
   `*.pem` is git-ignored as a safety net, but do not keep the file in the repo folder.
2. Set the environment for the service (PowerShell, same terminal that starts it):
   ```
   $env:SP3_JWT_PRIVATE_KEY_FILE = "C:\sp3-secrets\sp3-jwt-private.pem"
   $env:SP3_BOOTSTRAP_ADMIN_EMAIL = "you@yourcompany.com"
   $env:SP3_BOOTSTRAP_ADMIN_PASSWORD = "<a strong password of 12+ characters>"
   ```
3. Start the service (`local` profile). Log shows that the initial platform administrator was created. Then **remove the two bootstrap variables**
   (`Remove-Item Env:SP3_BOOTSTRAP_ADMIN_EMAIL, Env:SP3_BOOTSTRAP_ADMIN_PASSWORD`).
4. The first sign-in must be followed by `POST /api/v1/auth/change-password`; until then the account has no permissions.
5. Tests need no key: `AuthApiIT` generates its own in memory.
