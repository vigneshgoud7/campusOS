# Repository layout and implementation roadmap

## Target checkout

```text
campusOS/
  CampusOS_Complete_Project_Blueprint.docx
  PROJECT_STATUS.md
  README.md
  backend/
    mvnw, mvnw.cmd, .mvn/, pom.xml
    src/main/java/.../campusos/
      application/                 cross-module command coordination
      identity/ organization/ authorization/
      workflow/ resource/ reservation/ maintenance/
      documents/ notification/ reporting/ audit/
    src/main/resources/db/migration/
    src/test/java/
  frontend/
    src/app/                       shell, routing and providers
    src/features/                  screens colocated with feature tests
    src/components/ui/
    src/api/generated/
  infrastructure/                  Compose, Nginx, Keycloak configuration
  observability/                   scrape configuration, dashboards and alerts
  tests/                           Playwright, k6, fixtures and recovery drills
  docs/                            requirements, designs, contracts and runbooks
    adr/                           accepted decisions and superseding records
  .github/workflows/               build, test, scan and package
```

Phase 1 creates the design documents and root status file. Later phases populate this target layout. Each backend domain exposes a small public API at its package root. Place controllers, entities, repositories and service implementations in internal subpackages. Keep cross-module wiring visible in application. Tests mirror the domain under test.

## Incremental delivery

Deliver a working UI path and its tests with each applicable backend slice. Update status, decisions and API contracts at each gate. Later integration phases refine existing screens. Estimate dates after the pilot workflow and team capacity are known.

| Phase | Deliverable | Exit evidence |
|---|---|---|
| 1 · Requirements and architecture | PRD/SRS, system and interaction diagrams, contracts, logical ERD, technology decisions, repository plan and review | Check source coverage, relational references and local links. Present for review before setup. |
| 2 · Repository and environment | Wrapper, BOM and npm lock, minimal SPA/API, local PostgreSQL, Compose profiles, configuration example and README | Clean local startup, Java 25 build, TS build and API-to-browser smoke test. Verify compatibility and licenses before pinning versions. |
| 3 · Database and migrations | Flyway hierarchy, scoped keys, range constraints, RLS roles, history and event infrastructure | Empty and upgrade migrations on real PostgreSQL, constraint and missing-context tests, initial query plans |
| 4 · Authentication and tenancy | Keycloak login, session, logout/recovery, tenant picker, MFA policy, CSRF, protected route and scope context | Two synthetic institutions, disabled-member, revoked-session, stale-tab, RLS pool reuse and CSRF tests |
| 5 · Organization and roles | Campus/department/lab/club, grant and membership screens, scoped authorization service | Exercise each role, deny cross-campus changes and grants above delegated scope |
| 6 · Workflow engine | Draft/publish editor, request form, tracking timeline and inbox, allowlisted DAG evaluator and review tasks | Property-test graph validation, replay decisions concurrently, return/resubmit and prove version pinning |
| 7 · Resources and reservations | Catalog, policy, calendar/list, allocation, conflict handling, cancellation and custody | Race 100 independent eligible requests on one slot. Inspect winner, 409 responses, adjacency, duplicate keys and all-or-nothing writes |
| 8 · Maintenance | Ticket intake, dispatcher board, technician view, SLA tracking and closures | Run lifecycle including reopening, race booking and outage, verify existing-booking impact and restoration |
| 9 · Documents and notifications | Private intents, quarantine, scan, authorized downloads, inbox, preferences and SSE. Use DB-backed worker first. | Invalid files and forged parent IDs denied, inbox replay deduplicated, cursor reconnect and tenant switch tested |
| 10 · Async reliability | RabbitMQ transport, email delivery, durable jobs, confirms/acks, jitter, bounded retries, retry/DLQ view | Broker outage, crash on either side of commit, lease expiry, duplicate delivery and email timeout scenarios |
| 11 · UX integration | Role dashboards, responsive shell, search, themes, profile, empty/error states and accessible forms across live endpoints | Playwright journeys, keyboard/axe checks and conflict refresh. Add advanced visual builder after core editor passes |
| 12 · Analytics and reporting | Scoped counts, utilization, SLA and decision duration, audit explorer, CSV generation | Validate denominators with closures, permission-filtered totals, async export and revocation at download |
| 13 · Cache and performance | Profile hot reads, tune queries and pooling, add scoped Redis caching/shared sessions as justified | Before/after plans, cache invalidation and failure tests, session continuity across replicas |
| 14 · Security and automated tests | Complete route/role matrix, secure uploads, redaction, rate limits, supply-chain checks and architecture tests | Verify every protected path including workers, SSE and exports. Resolve critical security defects |
| 15 · Delivery and observability | Reproducible Compose stack, Nginx, CI image build/scan, restricted metrics, dashboards, backups, rollback runbook | Clean start and smoke test, graceful shutdown, alert exercise and isolated restore. External publishing/deployment requires authorization |
| 16 · Load and failure simulation | Versioned seed, 50-user mix over 10k resources, separate 100-contender race and failure drills | Report actual p95, errors, event lag, queue depth, plans, environment, RPO/RTO and deviations from targets |
| 17 · Final review and interview preparation | README, ADRs, OpenAPI, deployment and recovery guides, benchmark evidence and reproducible demo | Replay the demonstration below from a clean environment. Label implemented, measured and proposed capabilities |

Advanced backlog follows core gates. Extend Phase 6 with delegation, parallel joins and automatic escalations after single-review races pass. Extend Phase 7 with expiring holds, waitlist offers, all-or-none multi-resource locking, recurrence and shared-capacity tests. Evaluate Timefold on synthetic schedules only after ordinary bookings are correct. Re-run isolation, concurrency, accessibility and load gates after each extension.

## Demonstration acceptance script

1. Provision Alder and Birch and distinct scoped memberships. Sign in as the Alder student, submit a lab request and show the pinned workflow and advisory calendar.
2. Review as faculty and then HOD. Submit a competing eligible request for the same lab/hour. Complete both final approvals concurrently and show one allocation, the other conflict, both decisions and their audit trails.
3. Start another request on version 1, publish version 2 with a changed branch, and compare its execution to a fresh version 2 request.
4. Report a broken lab asset, attach evidence, triage and assign it. The technician sees assigned work. Activate the outage, verify new overlapping bookings are denied, then resolve and restore availability.
5. Interrupt a consumer after commit and before acknowledgement. Restart it, show redelivery and a single durable inbox record. Trace the request using its correlation ID.
6. Attempt to read Alder data as a Birch member, including by direct object ID and export. Show the denial and inspect authorized, scoped operational charts and audit history as the Alder administrator.

Keep seeded identities fictional, avoid credentials in version control and retain test outputs with reproducible commands. Document actual measurements alongside their workload assumptions.
