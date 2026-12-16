# Logical schema and entity relationships

Read the four views as one logical ER diagram. Repeated entities connect views. Each tenant_id references institutions.id. Every scoped table has a UUID primary key and UNIQUE (tenant_id, id). Every reference between scoped tables includes tenant_id on both sides. Columns shown are the fields needed to understand keys and behavior. The [versioned Flyway migrations](../backend/src/main/resources/db/migration) contain the physical schema and added enforcement columns.

## Phase 3 implementation

V1 creates the institution hierarchy, identity tables and 11 role definitions. V2 binds workflow executions to an immutable publication and request revision. V3 connects bookings, policies, resources and maintenance. V4 adds evidence, reports, audit, notifications, outbox and job records. V5 grants the runtime login access and installs tenant policies after all constraints exist. Flyway tracks these versions separately from the 39 domain tables.

The 32 tables containing tenant_id use forced RLS with USING and WITH CHECK. Institution rows also use forced RLS keyed on id. The runtime login can read global role/permission definitions. Global identities, platform operations and Flyway history have separate privileges. A trusted caller binds an authorized institution **inside each transaction** using parameterized `select set_config('campusos.tenant_id', ?, true)`. Commit or rollback clears that transaction's context before a pooled connection is reused. Tenant selection by the future authentication layer must validate membership first. Anyone holding the runtime database credential is a trusted application process and can set this context. [PostgreSQL row security](https://www.postgresql.org/docs/18/ddl-rowsecurity.html)

The database restricts runtime writes to published graphs, revisions, decisions, policy revisions and audit history to inserts. A reservation references a policy for the same resource. Its allocation must match its resource and requested interval. A pending reservation has no allocation. The partial GiST exclusion arbitrates active overlaps. Deactivating an allocation frees the interval while retaining its history. Both allocation and closure triggers write the same resource's availability_revision in the transaction. A new allocation waits for a concurrent outage and rechecks closures. A closure can take effect across existing bookings so staff can handle the impact. Use the named exclusion constraint or closure error when mapping conflicts in the later reservation API. [PostgreSQL range constraints](https://www.postgresql.org/docs/18/rangetypes.html)

## Institution and access

```mermaid
erDiagram
    institutions {
        uuid id PK
        text slug
        text name
        text status
    }
    campuses {
        uuid id PK
        uuid tenant_id FK
        text name
        text iana_zone
    }
    departments {
        uuid id PK
        uuid tenant_id FK
        uuid campus_id FK
        text name
    }
    clubs {
        uuid id PK
        uuid tenant_id FK
        uuid campus_id FK
        text name
    }
    laboratories {
        uuid id PK
        uuid tenant_id FK
        uuid department_id FK
        text name
    }
    users {
        uuid id PK
        text issuer
        text subject
        boolean enabled
        jsonb preferences
    }
    memberships {
        uuid id PK
        uuid tenant_id FK
        uuid user_id FK
        text status
        text display_name
    }
    roles {
        uuid id PK
        text code
        text label
    }
    permissions {
        uuid id PK
        text code
    }
    role_permissions {
        uuid id PK
        uuid role_id FK
        uuid permission_id FK
    }
    role_grants {
        uuid id PK
        uuid tenant_id FK
        uuid membership_id FK
        uuid role_id FK
        uuid campus_id FK
        uuid department_id FK
        uuid club_id FK
        uuid laboratory_id FK
        timestamptz valid_from
        timestamptz valid_until
    }
    platform_grants {
        uuid id PK
        uuid user_id FK
        uuid role_id FK
        timestamptz valid_until
    }
    platform_audit_events {
        uuid id PK
        uuid operator_id FK
        uuid institution_id FK
        text action
        text reason
        timestamptz occurred_at
        text correlation_id
    }
    users ||--o{ platform_audit_events : performs
    institutions o|--o{ platform_audit_events : concerns
    institutions ||--o{ campuses : contains
    campuses ||--o{ departments : contains
    campuses ||--o{ clubs : hosts
    departments ||--o{ laboratories : oversees
    institutions ||--o{ memberships : admits
    users ||--o{ memberships : joins
    memberships ||--o{ role_grants : receives
    roles ||--o{ role_grants : assigns
    campuses o|--o{ role_grants : scopes
    departments o|--o{ role_grants : scopes
    clubs o|--o{ role_grants : scopes
    laboratories o|--o{ role_grants : scopes
    roles ||--o{ role_permissions : maps
    permissions ||--o{ role_permissions : enables
    users ||--o{ platform_grants : holds
    roles ||--o{ platform_grants : limits
```

## Approval definitions and execution

```mermaid
erDiagram
    workflow_definitions {
        uuid id PK
        uuid tenant_id FK
        uuid department_id FK
        text name
        jsonb draft_graph
        bigint version
    }
    workflow_versions {
        uuid id PK
        uuid tenant_id FK
        uuid definition_id FK
        bigint number
        jsonb graph
        timestamptz published_at
        uuid publisher_id FK
    }
    requests {
        uuid id PK
        uuid tenant_id FK
        uuid requester_id FK
        uuid workflow_version_id FK
        uuid club_id FK
        text state
        bigint version
    }
    request_revisions {
        uuid id PK
        uuid tenant_id FK
        uuid request_id FK
        bigint number
        jsonb snapshot
        timestamptz submitted_at
    }
    workflow_instances {
        uuid id PK
        uuid tenant_id FK
        uuid request_id FK
        text state
        bigint version
    }
    node_executions {
        uuid id PK
        uuid tenant_id FK
        uuid request_id FK
        uuid instance_id FK
        uuid revision_id FK
        text node_key
        bigint attempt
        text state
        jsonb evaluation
    }
    approval_tasks {
        uuid id PK
        uuid tenant_id FK
        uuid execution_id FK
        uuid assignee_id FK
        text state
        timestamptz due_at
        bigint version
    }
    decisions {
        uuid id PK
        uuid tenant_id FK
        uuid task_id FK
        uuid actor_id FK
        text outcome
        text reason
        timestamptz decided_at
    }
    departments o|--o{ workflow_definitions : scopes
    memberships ||--o{ workflow_versions : publishes
    workflow_definitions ||--o{ workflow_versions : publishes
    workflow_versions ||--o{ requests : governs
    memberships ||--o{ requests : submits
    clubs o|--o{ requests : sponsors
    requests ||--|{ request_revisions : snapshots
    requests ||--o| workflow_instances : runs
    workflow_instances ||--o{ node_executions : executes
    requests ||--o{ node_executions : constrains
    request_revisions ||--o{ node_executions : supplies
    node_executions ||--o{ approval_tasks : assigns
    memberships ||--o{ approval_tasks : reviews
    approval_tasks ||--o| decisions : concludes
    memberships ||--o{ decisions : decides
```

## Resources, reservations and facilities

```mermaid
erDiagram
    resources {
        uuid id PK
        uuid tenant_id FK
        uuid campus_id FK
        uuid department_id FK
        uuid laboratory_id FK
        uuid manager_id FK
        text type
        text name
        bigint capacity
        text status
        bigint version
    }
    resource_policies {
        uuid id PK
        uuid tenant_id FK
        uuid resource_id FK
        bigint revision
        jsonb rules
        timestamptz effective_at
    }
    reservations {
        uuid id PK
        uuid tenant_id FK
        uuid request_id FK
        uuid resource_id FK
        uuid policy_id FK
        tstzrange requested_slot
        text state
        bigint version
    }
    allocations {
        uuid id PK
        uuid tenant_id FK
        uuid reservation_id FK
        uuid resource_id FK
        tstzrange slot
        boolean active
    }
    resource_closures {
        uuid id PK
        uuid tenant_id FK
        uuid resource_id FK
        uuid ticket_id FK
        tstzrange slot
        text reason
    }
    custody_events {
        uuid id PK
        uuid tenant_id FK
        uuid reservation_id FK
        uuid actor_id FK
        text action
        timestamptz occurred_at
    }
    maintenance_tickets {
        uuid id PK
        uuid tenant_id FK
        uuid reporter_id FK
        uuid resource_id FK
        uuid campus_id FK
        text location
        text category
        text description
        text priority
        text severity
        uuid assignee_id FK
        timestamptz due_at
        text state
        bigint version
    }
    ticket_events {
        uuid id PK
        uuid tenant_id FK
        uuid ticket_id FK
        uuid actor_id FK
        text from_state
        text to_state
        text notes
        timestamptz occurred_at
    }
    campuses ||--o{ resources : locates
    departments o|--o{ resources : owns
    laboratories o|--o{ resources : houses
    memberships o|--o{ resources : manages
    resources ||--o{ resource_policies : governs
    resource_policies ||--o{ reservations : applies
    requests ||--o| reservations : proposes
    resources ||--o{ reservations : requested
    reservations ||--o{ allocations : obtains
    resources ||--o{ allocations : excludes
    resources ||--o{ resource_closures : blocks
    maintenance_tickets o|--o{ resource_closures : causes
    reservations ||--o{ custody_events : tracks
    memberships ||--o{ custody_events : records
    memberships ||--o{ maintenance_tickets : reports
    memberships o|--o{ maintenance_tickets : assigned
    campuses ||--o{ maintenance_tickets : locates
    resources o|--o{ maintenance_tickets : affects
    maintenance_tickets ||--|{ ticket_events : records
    memberships ||--o{ ticket_events : updates
```

## Files, delivery and operations

```mermaid
erDiagram
    documents {
        uuid id PK
        uuid tenant_id FK
        uuid owner_id FK
        uuid request_id FK
        uuid ticket_id FK
        uuid report_id FK
        text object_key
        text object_version
        text digest
        bigint bytes
        text mime
        text state
        timestamptz retain_until
    }
    upload_intents {
        uuid id PK
        uuid tenant_id FK
        uuid document_id FK
        bigint expected_bytes
        timestamptz expires_at
        text state
    }
    notifications {
        uuid id PK
        uuid tenant_id FK
        uuid recipient_id FK
        uuid event_id
        bigint sequence
        timestamptz read_at
        text summary
    }
    deliveries {
        uuid id PK
        uuid tenant_id FK
        uuid notification_id FK
        text channel
        bigint attempts
        timestamptz next_at
        text state
        text provider_ref
    }
    audit_events {
        uuid id PK
        uuid tenant_id FK
        uuid actor_id FK
        text action
        text target_kind
        uuid target_id
        timestamptz occurred_at
        text trace_id
        jsonb changes
    }
    outbox_events {
        uuid id PK
        uuid tenant_id FK
        text event_type
        uuid aggregate_id
        bigint schema_version
        jsonb payload
        text state
        bigint attempts
        timestamptz next_at
        timestamptz lease_until
        bigint fence
        text trace_id
    }
    processed_events {
        uuid id PK
        uuid tenant_id FK
        text consumer
        uuid event_id
        timestamptz committed_at
    }
    scheduled_jobs {
        uuid id PK
        uuid tenant_id FK
        text dedup_key
        text type
        jsonb payload
        timestamptz run_at
        text state
        timestamptz lease_until
        bigint fence
        bigint attempts
    }
    report_runs {
        uuid id PK
        uuid tenant_id FK
        uuid requester_id FK
        jsonb filters
        text watermark
        text state
        uuid job_id FK
    }
    idempotency_records {
        uuid id PK
        uuid tenant_id FK
        uuid actor_id FK
        text operation
        text client_key
        text fingerprint
        bigint http_status
        jsonb result
        timestamptz expires_at
    }
    memberships ||--o{ documents : owns
    requests o|--o{ documents : supports
    maintenance_tickets o|--o{ documents : evidences
    report_runs o|--o{ documents : produces
    documents ||--o{ upload_intents : authorizes
    memberships ||--o{ notifications : receives
    notifications ||--o{ deliveries : schedules
    outbox_events ||..o{ notifications : originates
    outbox_events ||..o{ processed_events : deduplicates
    memberships o|--o{ audit_events : acts
    memberships ||--o{ idempotency_records : commands
    memberships ||--o{ report_runs : requests
    scheduled_jobs ||--o| report_runs : executes
```

## Integrity and ownership rules for migrations

- Institution slug, (issuer, subject), role code and permission code are unique globally. The role-to-permission mapping is unique per pair. Scope-free platform grants accept only the platform role and are checked on control-plane endpoints. Platform provisioning needs its own restricted append-only control-plane audit stream, outside institution content. Tenant grant rows exclude platform roles.
- Membership is unique per (tenant_id, user_id). Each grant names at most one non-null campus, department, club or lab. An all-null scope means institution-wide. Bound validity and deduplicate equal grants. Club-organizer authority requires a club-scoped grant. For departments with a campus parent, use a composite FK including campus on resource assignments to prevent contradictions. Similarly constrain lab/department and ticket campus/resource pairs.
- A resource belongs to a campus and can identify an owning department or lab. Model a bookable lab room as a resource within that lab. Require positive capacity. Resource policy revisions are immutable, unique per resource and revision, and include opening hours, lead-time limits and approval rules. Validate these typed structures at publish. A reservation's policy and allocation's resource must match its resource using composite keys.
- Lock definition on publication. Unique (tenant_id, definition_id, number). Published graph rows reject UPDATE and DELETE for runtime roles. Resolve current publication by greatest published number under definition lock. Requests pin that version. Unique request revision number per request. Keep snapshots and decisions append-only. Bind execution revision and instance to the same request via shared request_id and composite references. One instance per submitted request, one execution per instance/node/revision/attempt, one decision per task and unique (execution_id, assignee_id). Mutable aggregates use numeric expected versions.
- In the exclusive core each request has at most one reservation. Check finite nonempty [start,end) ranges with lower < upper. Retain cancelled allocations as inactive. Add a partial unique index for one active allocation per reservation. Use btree_gist with **EXCLUDE USING gist (tenant_id WITH =, resource_id WITH =, slot WITH &&) WHERE (active)**. Each reservation transition, resource policy edit, outage and availability-changing command takes the resource lock before checking blockers. GiST exclusion protects booking against booking. Closure/booking races also require the shared lock protocol. [PostgreSQL range constraints](https://www.postgresql.org/docs/current/rangetypes.html)
- Ticket must have a resource or a nonblank location. Resolution requires notes. Require a current eligible assignee at assignment and validate transitions in the owner module. Ticket history records each change. Store a closure interval with optional unbounded upper end for an ongoing outage. Safely end the interval on restoration.
- Each document links to exactly one request, ticket or report and has a unique tenant/object key. Persist upload intent expiry and expected digest/size/type. Restrict state transitions and pin scanned object version. Report jobs can generate service-owned artifacts on behalf of the requesting member.
- Unique (tenant_id, consumer, event_id), (tenant_id, recipient_id, event_id), (tenant_id, notification_id, channel), (tenant_id, dedup_key) for jobs and (tenant_id, actor_id, operation, client_key) for replay. Event IDs in consumer tables are logical references so an outbox retention purge cannot erase delivery history. Inbox sequence is an ordered recipient cursor allocated under a recipient lock through commit. Audit target IDs and trace IDs are historical identifiers. System actions carry a service identity and nullable member actor.
- Apply NOT NULL to required fields, enum/check constraints to states, channels and decisions, nonnegative checks to counts and positive lengths to intervals. Restrict cascades across owners. Suspend or archive institutions, members and resources referenced by history. Retention jobs purge eligible artifacts and dedup records after the documented replay horizon.

## Isolation and query plan

The runtime role is a non-owner with no BYPASSRLS. A separate migration role applies Flyway changes. Use both USING and WITH CHECK predicates on tenant tables comparing tenant_id to a validated transaction-local setting. Missing or blank settings fail closed. Use a narrow self-membership discovery operation keyed by authenticated user for bootstrap. Global identity, role catalog and platform metadata have explicit privileges. Treat reporting projections, jobs, uploads and audit reads as tenant data. RLS is a second boundary below service authorization. [PostgreSQL row security](https://www.postgresql.org/docs/current/ddl-rowsecurity.html)

| Query | Proposed index | Verification on representative data |
|---|---|---|
| Reviewer inbox | (tenant_id, assignee_id, state, due_at, id) | Inspect bounded ordered page and tiebreaker |
| Resource search | (tenant_id, campus_id, type, id), optional pg_trgm on name | Measure with selective and broad filters before adding text indexes |
| Reservation calendar | GiST on active allocations, GiST on closure tenant/resource/slot | Analyze overlap scans and actual candidate rows |
| Ticket board and audit timeline | (tenant_id, state, due_at, id) and (tenant_id, occurred_at DESC, id) respectively | Confirm tenant prefix, stable pages and scan sizes |
| Ready work | Partial index on (tenant_id, next_at, id) for pending outbox and equivalent run_at for jobs | Compare polling cost under backlog and after draining |
| Inbox and dedup | Recipient/sequence and unique dedup keys | Verify cursor resumption and cheap duplicate detection |

Run EXPLAIN (ANALYZE, BUFFERS) on seeded staging reads with the real non-owner role and tenant context. Compare plans, rows estimated/returned, heap reads, sorts and execution time before/after each index. Record actual output with seed and settings in the benchmark report. Indexes cost storage and writes. Partition audit/outbox histories only when measured maintenance or retention work warrants it.
