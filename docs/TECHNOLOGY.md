# Technology decisions and compatibility

## Phase 2 resolved baseline · 16 December 2026

| Component | Selected version and evidence |
|---|---|
| JVM and build | Eclipse Temurin 25.0.5.1, Maven Wrapper 3.3.4, Maven 3.9.16. Linux builder compiles with release 25. Maven ZIP SHA-256 is enforced in the wrapper properties. Wrapper source ZIP SHA-256 was 6cb584c2bc907b849a0b931d8266d3ff3214cdd3127115ed4f49fb7176413d36. |
| Spring | Spring Boot 4.2.0 parent, Framework 7.1.0, Tomcat 11.0.27, Modulith BOM 2.2.0. The packaged MVC app starts and Modulith verification passes on this JDK. [Spring Boot system requirements](https://docs.spring.io/spring-boot/system-requirements.html) · [Spring project generations](https://spring.io/projects/generations/) |
| Data and tests | PostgreSQL 18.7, pgJDBC 42.7.14, Flyway 12.11.0, JUnit Jupiter 6.1.3. The JDBC request and Flyway compatibility suite exercised the running PostgreSQL server. The probe owns a temporary schema. The MapStruct 1.6.3 test both compiles and calls the generated record mapper. |
| HTTP contract | springdoc 3.3.0 served OpenAPI 3.1.0. For this slice we selected openapi-typescript 7.13.0 and openapi-fetch 0.17.0 to produce a typed fetch client without adding a second JVM toolchain to frontend development. The contract and generated schema ship together. [Springdoc compatibility matrix](https://springdoc.org/faq.html) |
| Browser | Host Node 24.15.0, npm 11.4.2, React/DOM 19.3.1, TypeScript 5.9.3, Vite 8.4.4 and Playwright 1.66.0. Vite's published engine range includes this Node version. Exact transitive versions and integrity hashes are in frontend/package-lock.json. |
| Later UI components | Registry peer metadata for @fullcalendar/react 6.1.22 includes React/DOM 19 and requires @fullcalendar/core ~6.1.22. @xyflow/react 13.1.0 requires React/DOM and corresponding types ≥18. Recheck and run feature tests when these components enter their phases. |

The [Compose file](../compose.yaml) and the backend/frontend Dockerfiles pin service and base-image digests. The verify command in the [README](../README.md) reproduces the effective POM under .local/evidence. The dependency lock covers the current slice. Re-evaluate patches, support and image provenance when refreshing it.

For local development, retain Apache wrapper notices, use the community PostgreSQL/Flyway migration path and the standard React, Vite, Nginx and Keycloak distributions. Docker Desktop is an installed development prerequisite. No paid add-on or hosted service is required by this slice. Review image-layer notices, dependency licenses and institutional redistribution terms before publishing images. The S3-compatible product and its license remain a Phase 9 decision.

## Phase 1 selection criteria

Java 25 is the requested language baseline. The official Spring Boot 4.2.0 requirements include Java 25 within the supported JDK range and specify Maven 3.6.3 or later. That establishes a candidate runtime combination. It does not verify every annotation processor, test agent, starter or container image. [Spring Boot system requirements](https://docs.spring.io/spring-boot/system-requirements.html)

Springdoc documents its 3.x line for Boot 4. The Spring Modulith appendix is the starting point for its Boot pairing. The matrix consulted did not establish an exact tested pairing for Boot 4.2. Keep exact runtime and plugin versions open until Phase 2 resolves a supported BOM combination. [Springdoc compatibility matrix](https://springdoc.org/faq.html) · [Spring Modulith compatibility appendix](https://docs.spring.io/spring-modulith/reference/appendix.html)

Before locking versions, check released BOM metadata, support windows, Java 25 compatibility for MapStruct and test tooling, Flyway's PostgreSQL database module, JDBC driver/server support, npm engines and peer ranges for React, Vite, FullCalendar and React Flow. Compile with the Maven Wrapper and a Java 25 toolchain, start the context, run module verification, migrate a real Postgres container, fetch OpenAPI and compile its generated client. Exercise OIDC in the same-origin dev profile. Record the effective POM, npm lockfile, wrapper checksum, image digests, licensing decisions and exact results. Repeat for optional dependencies in the phase that introduces them.

## Selection register

| Technology | Job and trade-off |
|---|---|
| Java 25, Spring Boot, MVC, Jackson, Maven Wrapper | Typed domain logic, servlet HTTP/JSON boundary, repeatable build. Blocking JDBC keeps transactions simple and requires bounded connection pools. |
| Spring Modulith, ArchUnit | Verify domain API boundaries and dependency cycles in one deployable. Each module needs an explicit owner and public surface. |
| Spring Security, Keycloak, Spring Session | OIDC login, MFA/recovery, authorization filters and revocable browser sessions. Identity provider and session availability become dependencies. |
| Jakarta Validation, MapStruct | Validate DTO shape at ingress and generate explicit DTO mappings. Business invariants still live in services and the DB. |
| JPA, Hibernate, HikariCP, JDBC | CRUD, optimistic versions and pooled connections. Use narrow JDBC operations for range constraints, savepoints, claims and analytical projections on the same transaction. |
| PostgreSQL, Flyway | Source of truth, MVCC, row security, GiST and versioned migrations. PostgreSQL-specific correctness must be tested against PostgreSQL. |
| OpenAPI, Swagger UI, OpenAPI Generator | Machine-checkable API, interactive exploration and a typed TS client. Generated diffs become contract review material. |
| Private S3-compatible storage | Streams file bytes outside database transactions. Validate local image license and versioning support, and reconcile metadata/object failures. |
| DB outbox, Spring Scheduler | Durable event intent and periodic claims from day one. Polling introduces latency and index load. |
| RabbitMQ, Spring AMQP | Introduce in Phase 10 for independently retried consumers, routing and backpressure. Confirms, acknowledgements and dedup require operational tests. |
| Quartz, Timefold Solver | Add Quartz for persistent calendars/misfire rules when the DB job table becomes insufficient. Timefold proposes advanced timetables after hard constraints and a scoring model are defined. |
| Redis, Spring Data Redis | Externalize sessions for replicas, cache measured hot reference reads. TTL, invalidation, fallback and tenant keys are mandatory design costs. |
| React, TypeScript, Vite, React Router | Typed interactive SPA, fast development build and nested institution-aware routes. API guards protect every action. |
| Tailwind CSS, shadcn/ui, Lucide React | Shared responsive layouts, accessible primitives and labelled icons. Test composed components with keyboard and screen reader. |
| TanStack Query, Zustand | Cache and invalidate remote data by tenant and scope. Keep local navigation and display state in a small UI store. |
| React Hook Form, Zod | Efficient typed forms with actionable feedback. Duplicate critical validation at the server boundary. |
| FullCalendar, Recharts, React Flow, TanStack Table | Campus-zone calendar, operational charts, advanced graph editor and paged admin tables. Supply list, table or form alternatives. Load heavy views by route. |
| Docker, Compose, Nginx | Reproducible local services, volumes, health probes and same-origin proxy. Single-host deployment is affordable and needs off-host backups. |
| GitHub Actions, Actuator, Micrometer, Prometheus, Grafana | Build and verify artifacts, expose restricted health/metrics, scrape and graph latency, conflicts and queue age. Keep identifiers out of metric labels. |
| JUnit, Mockito, AssertJ, jqwik | Deterministic unit cases, isolated boundaries, readable assertions and generated DAG/interval properties. |
| Spring Boot Test, MockMvc, Testcontainers, WireMock | Verify service wiring, API errors, real DB constraints and recoverable dependency failures. Containers add runtime to CI. |
| Vitest, React Testing Library, Playwright, axe, k6 | Exercise component behavior, full browser journeys, accessibility and reproducible concurrency/load. Keep race invariants distinct from latency measurements. |

Use scanning and SBOM generation in CI, redacted structured logs with correlation IDs and tested secret rotation. Introduce deeper tracing when API-to-worker failures require it. A managed database, managed object store or replicated broker is a future hosting decision subject to budget and authorization.
