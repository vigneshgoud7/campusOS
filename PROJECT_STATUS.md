# CampusOS project status

**Phase 1 approved. Phase 2 local environment built and verified · awaiting review · 16 December 2026.**

## Phase 2 delivery

Initialized the local Git repository on main. Added the Java 25 Maven Wrapper backend, React/TypeScript/Vite frontend, generated API types, Nginx same-origin proxy, PostgreSQL with a dedicated runtime login, optional Keycloak development realm and a Compose verification profile. Secrets are generated on the developer's machine and ignored by Git. The [setup guide](README.md) gives startup, build, verification and shutdown commands. [Technology decisions](docs/TECHNOLOGY.md) records versions, checksums, compatibility checks and the typed-client generator choice.

| Check actually run | Observed result |
|---|---|
| Java 25 container build and Maven Wrapper verify | Spring Boot 4.2.0 executable jar built. Modulith 2.2.0 boundary verification passed. MapStruct 1.6.3 generated and invoked a record mapper. |
| Compose verify profile, clean Maven build | 3 Java tests passed, 0 failures/errors/skips. Flyway migrated a temporary schema on PostgreSQL 18.7, validated it, replayed with zero pending migrations and cleaned up. Effective POM saved locally. |
| Live OpenAPI generation and frontend builds | Retrieved the running API's OpenAPI 3.1 document. Generated TypeScript schema compiled. Host TypeScript/Vite build and Linux Docker build from npm ci succeeded. |
| Local Compose startup | PostgreSQL, API and web health probes passed. Browser reached the deployed SPA and successfully queried PostgreSQL over the same-origin API. |
| Playwright smoke suite with optional identity profile | Edge passed 3 tests covering live DB status, simulated 503 and successful retry, and a loopback Keycloak PKCE login with signed ID-token validation. |

Two startup issues surfaced during verification. The Linux wrapper selected a different archive format until unzip was installed, and the API runtime needed curl for its health probe. The local Keycloak realm mount also needed Keycloak's required import filename. The corrected configuration was rebuilt and exercised.

**Review boundary.** Phase 3 awaits approval. Domain schema, tenant RLS, real application login/sessions, feature screens, production deployment and performance measurements remain pending. The Flyway fixture and OIDC client are Phase 2 compatibility probes. The tests exercised the recorded versions on this Windows/Docker Desktop host. Pilot service levels remain targets.

## Approved Phase 1 baseline

Read the full CampusOS v1.0 blueprint and the build brief. The repository contained the blueprint at intake. The [review index](docs/README.md) links the product/SRS baseline, architecture and module boundaries, application contracts, logical data model, technology choices and all 17 delivery gates.

| Decision proposed for review | Reason |
|---|---|
| One modular application, eleven domain modules, one PostgreSQL write boundary | Preserve module ownership and atomic cross-domain commands |
| Immutable workflow publications and submission revisions | Keep policy and reviewer history explainable |
| Pending requests hold no capacity. A contested final allocation records conflict and returns 409. | Allow competing reviews while preserving exclusive booking |
| Serialize outages and bookings on the resource. Flag existing affected bookings for staff follow-up. | Activate closures immediately and preserve an accountable rebooking process |
| Pilot uses elapsed-time SLAs, sensitive self-approval blocked, DB-backed worker before RabbitMQ | Establish deterministic behavior and recovery before adding operational complexity |

**Pending institutional policy.** Validate existing bookings during outages, cancellation eligibility, role delegation, SLA calendars and retention with a campus owner before a real pilot. The [roadmap](docs/ROADMAP.md) defines the evidence required at each remaining gate.
