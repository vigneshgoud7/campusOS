# CampusOS

CampusOS is an institutional workflow and resource reservation platform in development. Phase 2 supplies a local development stack and a connection-status screen. Opening it makes a same-origin request through Nginx to the Java API, which executes a read on PostgreSQL. The [design index](docs/README.md) and [project status](PROJECT_STATUS.md) track the product and its implementation.

## Start locally

Use Docker Desktop with the Linux engine and Compose v2. Run these commands from the repository root in PowerShell. The first build downloads pinned dependencies and images.

```powershell
./infrastructure/init-local.ps1
docker compose up -d --build --wait
```

Open [CampusOS](http://127.0.0.1:18080) and choose **Check again**. The screen should show **PostgreSQL connected**. The [OpenAPI contract](http://127.0.0.1:18081/v3/api-docs) and [Swagger UI](http://127.0.0.1:18081/swagger-ui/index.html) are exposed on loopback for development. PostgreSQL listens on the Compose network. The app uses a dedicated login with limited privileges.

The initializer generates independent random passwords in a Git-ignored root `.env` and preserves an existing file. With another shell, copy `.env.example` to `.env` and fill each field with a separately generated secret before starting. Keep this file with the local data volume. Changing a password in the file alone cannot update an existing database role. To stop the services and keep PostgreSQL data, run `docker compose --profile identity down`.

## Build and verify

The backend Docker build uses the Apache Maven Wrapper, verifies the Maven distribution checksum, compiles with Java 25, runs tests and packages the Spring Boot jar. A local Java installation is optional. With JDK 25 and JAVA_HOME configured, use `backend/mvnw.cmd -f backend/pom.xml verify` from the root on Windows, or `sh backend/mvnw -f backend/pom.xml verify` with unzip available on Unix.

For an existing Phase 2 checkout, rerun `./infrastructure/init-local.ps1` before Compose startup. It adds the migration password while preserving existing credentials. Compose runs the `provision` job to create the dedicated migration login and install btree_gist. The `migrate` job applies and validates Flyway V1–V5 in the campusos schema. The API starts after both jobs exit successfully. To revalidate the running database, use `docker compose run --rm --no-deps migrate`. Keep published migration files unchanged and add new versions for later changes.

The verification profile rehearses migration from an empty schema, upgrades a populated V2 schema, validates checksums, and replays V5. It exercises scoped reads and writes using the actual runtime login, tests concurrent booking and closure constraints, then removes its generated test schemas. It saves the effective Maven model and a seeded resource-search EXPLAIN ANALYZE plan under `.local/evidence/`.

```powershell
docker compose --profile verify run --build --rm verify
```

For frontend development, install Node 24.15 or later in the 24.x line. In `frontend/`, run `npm ci`, then `npm run build` or `npm run dev`. The Vite dev server proxies API requests to the running backend on port 18081. To regenerate client types after an API contract change, run in `frontend/`:

```powershell
curl.exe -fsS http://127.0.0.1:18081/v3/api-docs -o openapi.json
npm run api:generate
npm run build
```

`openapi-typescript` generates the contract types and `openapi-fetch` uses them for the actual browser request. Review both the spec and generated schema when changing the API. The frontend Docker build runs `npm ci` from the lockfile, then type-checks and bundles the SPA.

## Browser and identity smoke tests

Start the core stack first. From `frontend/`, run `npx playwright install chromium` once and `npm run test:smoke`. To use an existing Edge installation on Windows, set `$env:CAMPUSOS_BROWSER_CHANNEL = 'msedge'` before running the tests. The suite checks a real page load, a simulated unavailable response and recovery through the real API.

To include the optional local OIDC provider, run from the root:

```powershell
docker compose --profile identity up -d identity
curl.exe -fsS --retry 30 --retry-all-errors --retry-delay 2 http://127.0.0.1:18080/auth/realms/campusos-dev/.well-known/openid-configuration -o NUL
cd frontend
$env:CAMPUSOS_TEST_IDENTITY = '1'
npm run test:smoke
```

The opt-in profile imports a fictional test realm into a disposable Keycloak development store. The browser probe runs an authorization-code flow with PKCE through the same Nginx origin, verifies state, exchanges the code and checks the signed ID token. Its public test client is confined to one loopback callback. Application sessions, tenant membership and authorization belong to Phase 4.

## Troubleshooting

- **No Docker connection.** Start Docker Desktop and select the Linux engine. Check `docker version` for both client and server.
- **The page reports a connection error.** Inspect `docker compose ps` and `docker compose logs --tail=60 api db`. Check the API directly at `http://127.0.0.1:18081/api/v1/environment`. Restore the original local credentials if the database volume predates a regenerated environment file.
- **A published port is busy.** The supplied tests and OIDC redirect use ports 18080 and 18081. Free those ports or update the bindings, Vite proxy, smoke-test origin and realm callback together.
- **Dependency downloads fail.** Check access to Maven Central, npm and the container registries. The Docker build caches Maven dependencies, and the verify profile retains a separate Maven cache volume.
