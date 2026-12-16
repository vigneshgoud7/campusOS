# System design

## Follow a laboratory request

A student at Alder Institute asks for Lab 2 from 10:00 to 11:00. Two students may see that hour as free. A faculty reviewer and then the department head can find both requests academically appropriate. Only the database transaction that successfully assigns the room may produce a confirmation. This distinction gives each component one question it can answer reliably. Workflow determines whether the institution approved the request. Reservation determines whether it obtained the room. Notification tells people what already committed.

## Runtime architecture

```mermaid
flowchart LR
    Browser["Student, staff or administrator"] -->|HTTPS via campus DNS| Edge[Nginx]
    Edge --> SPA[React static assets]
    Edge -->|REST and SSE| API[Spring Boot MVC]
    Browser <-->|OIDC redirect| IDP[Keycloak]
    API <-->|Code exchange| IDP
    API -->|Business rows, audit, outbox| DB[(PostgreSQL)]
    API --> Files[(Private S3-compatible store)]
    API -.->|Shared sessions and scoped cache| Cache[(Redis)]
    DB <-->|Lease, deduplicate, persist effects| Worker[Worker and scheduler profile]
    Worker -->|Scan or generate file| Files
    Worker -->|Critical alerts| Mail[SMTP or email provider]
    Worker -.->|Publish with confirm| MQ[RabbitMQ]
    MQ -.->|Consume then acknowledge| Worker
    API --> Metrics[Actuator and Micrometer]
    Worker --> Metrics
    Prom[Prometheus] -->|Scrape| Metrics
    Graf[Grafana] -->|Query| Prom
```

The first deployment serves the SPA and API at one origin, runs background polling in the same codebase and uses a private network for data services. The identity provider owns its own storage and credentials. TLS terminates at the reverse proxy. Keep management endpoints private. Disable proxy buffering for SSE and align idle timeouts with stream heartbeats. Dotted runtime paths enter with messaging or horizontal scaling. A single student-hosted VM has one failure domain.

## Module interactions

Solid arrows show synchronous calls to a public interface. Dotted arrows carry committed event envelopes. A thin application coordinator composes domain services for cross-module commands. It lives outside the domain packages and owns no domain tables. Splitting the coordinator from the engines prevents Workflow and Reservation from depending on each other.

```mermaid
flowchart TD
    Cmd[Application command coordinator] --> ID[Identity]
    Cmd --> Auth[Authorization]
    Auth --> ID
    Auth --> Org[Organization]
    Cmd --> W[Workflow]
    Cmd --> R[Reservation]
    R --> Res[Resource]
    Cmd --> M[Maintenance]
    Cmd --> Docs[Documents]
    Cmd --> Au[Audit]
    Cmd --> Out[Outbox port]
    Out -.-> N[Notification]
    Out -.-> Report[Reporting]
    Out -.-> Jobs[Scheduled work]
```

| Module | Owns and exposes |
|---|---|
| Identity | User identity, membership status and preferences. Resolve issuer/subject, enumerate own memberships, verify active member. |
| Organization | Institution, campus, department, club and lab hierarchy. Resolve scope ancestry and tenant status. |
| Authorization | Role catalog, permissions, role mapping and grants. Evaluate action against active membership, bounded scope and object attributes supplied by its owner. |
| Workflow | Definitions, immutable versions, submissions, instance, node, task and decision history. Publish, submit, decide, resume and record allocation outcome. |
| Resource | Catalog, policy, opening hours, custody policy and maintenance availability metadata via resource lookups. Expose a policy snapshot and a transaction-scoped resource lock for every availability writer. |
| Reservation | Booking lifecycle, actual checkout/return, exclusive allocations and closures. Confirm, release, close interval and query availability. |
| Maintenance | Ticket, assignments, SLA and transitions. Declare outage and restoration intent to coordinator. |
| Documents | Intent, attachment, validation, expiry and download authorization. Bind validated evidence to its owning object. |
| Notification | Recipient inbox, preferences and delivery attempts. Consume committed facts and expose scoped SSE/inbox. |
| Reporting | Projection upserts and report jobs. Build scoped aggregates and authorize generated exports. |
| Audit | Append-only history with actor, scope, action, reason, target, correlation and redacted changes. Expose bounded read queries. |

Aggregate owners validate their invariants. Cross-module references are IDs. Call public service interfaces inside one Spring transaction when a failure must roll back the whole command. Use committed events for work that may follow later. The outbox, job runner and idempotency store are infrastructure primitives. Consumers depend on published contracts. Modulith verification and ArchUnit forbid cycles and access to internal repositories. Relational foreign keys still protect references between owners.

## Architectural decisions and trade-offs

| Decision | Benefit | Cost or trigger to revisit |
|---|---|---|
| One modular application and one transactional database | Final approval, allocation, audit and outbox can commit together. A student can debug one call stack. | Releases are coupled. Extract workers first if queue load competes with interactive traffic. Extract a domain only when ownership, throughput and a distributed consistency contract justify it. |
| Shared schema with mandatory tenant keys and RLS | One migration stream and efficient connection use across institutions | Every query, FK, cache and job needs tenant discipline. Separate DBs become an option for unusually large or contractually isolated tenants. |
| Immutable graph and request snapshots | Explain an old decision after an administrator edits the template | Extra storage and explicit version retirement. Typed conditions limit the policies administrators can express. |
| Range exclusion and resource locks | PostgreSQL arbitrates concurrent allocations across all API replicas | Hot resources serialize. Keep transactions short and track lock wait separately from booking conflicts. |
| Transactional outbox with at-least-once consumption | Can recover notification intent after a crash or email outage | Delivery can lag or repeat. Deduplication records, retries and operator visibility are part of the design. |
| Same-origin session-based browser API | Tokens stay server-side and the server can revoke sessions | CSRF controls and shared session storage become operational requirements as replicas grow. |
| SSE and persisted inbox | Simple one-way updates, resume after disconnect | Long connections consume capacity. Bound streams per user, refetch on cursor expiry and measure proxy limits. |

## Path toward 100,000 users

Registered users alone do not size a deployment. Measure active tenants, peak concurrent sessions, booking attempts per hot resource, writes per second, SSE connections and report sizes. At pilot scale inspect slow queries and queue age first. Bound page sizes, use narrow projections, remove N+1 fetches and cap each Hikari pool so the sum across replicas and workers leaves database headroom.

As traffic grows, put interchangeable API replicas behind Nginx, externalize sessions in Redis and keep PostgreSQL authoritative. Cache reference data with keys containing tenant, scope when needed, policy version and TTL. Invalidate after commit. A cache outage can fall back to bounded DB reads. Session-store failure requires retry or fresh authentication. Never infer permissions, booking success or slot ownership from stale cache entries.

Separate workers, cap prefetch and use dedicated pools for exports. Track p95, errors, connection saturation, GiST contention, oldest unsent event, retry/dead-letter counts and SSE reconnects. If measurements justify it, add indexed report projections, read replicas for lag-tolerant aggregates, then partition large histories. Size storage, replicas and restore procedures using measured workload and paid-hosting approval. These are capacity hypotheses for future tests.
