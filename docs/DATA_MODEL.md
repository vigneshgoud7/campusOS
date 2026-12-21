# PostgreSQL schema and entity relationships

Read the four Mermaid views as a single ER diagram. They cover all 39 application tables, including the 30 core tables. Repeated entities connect the views. Each table has a UUID primary key. Every tenant-scoped table also has a required `tenant_id` foreign key to `institutions.id` and a unique `(tenant_id, id)` key. Most direct lines to `institutions` are omitted for readability. Foreign keys between tenant-owned tables include the tenant on both sides. See the constraint register after the diagrams for the full composite tuples. [Flyway migrations](../backend/src/main/resources/db/migration)

## Migration history and design

V1 creates the institution hierarchy, identity tables, and 11 role definitions. V2 creates workflow definitions, publications, and request execution. V3 adds resources, reservations, and maintenance. V4 adds documents, reporting, notifications, and asynchronous work. V5 installs runtime grants and forced row-level security. V6 and V7 add identity and organization operations. V8 adds atomic reservation allocation, V9 adds ticket history and outage restoration, and V10 adds workspace preferences.

V11 requires a ticket-linked outage to reference the same resource as its ticket. The new composite foreign key replaces the earlier ticket-only reference and validates existing rows. Standalone resource outages keep a null ticket ID. V12 adds a partial index for unread notifications.

Keep applied migrations intact and add a numbered Flyway script for each schema change. The migration job validates checksums before the API starts.

## Institution and access

```mermaid
erDiagram
    institutions {
        uuid id PK
        text slug UK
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
        uuid home_campus_id FK
        text status
        text display_name
        timestamptz valid_until
        text workspace_theme
    }
    roles {
        uuid id PK
        text code UK
        text label
    }
    permissions {
        uuid id PK
        text code UK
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
        text role_code FK
        uuid campus_id FK
        uuid department_id FK
        uuid club_id FK
        uuid laboratory_id FK
        timestamptz valid_from
        timestamptz valid_until
        timestamptz revoked_at
    }
    platform_grants {
        uuid id PK
        uuid user_id FK
        uuid role_id FK
        text role_code FK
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
    campuses o|--o{ memberships : home_campus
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
    requests ||--o{ request_revisions : snapshots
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
        bigint availability_revision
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
        booking_interval requested_slot
        text state
        bigint version
    }
    allocations {
        uuid id PK
        uuid tenant_id FK
        uuid reservation_id FK
        uuid resource_id FK
        booking_interval slot FK
        boolean active
    }
    resource_closures {
        uuid id PK
        uuid tenant_id FK
        uuid resource_id FK
        uuid ticket_id FK
        tstzrange slot
        text reason
        timestamptz restored_at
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
        ticket_state state
        text resolution_notes
        timestamptz escalated_at
        bigint version
    }
    ticket_events {
        uuid id PK
        uuid tenant_id FK
        uuid ticket_id FK
        uuid actor_id FK
        ticket_state from_state
        ticket_state to_state
        text notes
        timestamptz occurred_at
        bigint seq
    }
    campuses ||--o{ resources : locates
    departments o|--o{ resources : owns
    laboratories o|--o{ resources : houses
    memberships o|--o{ resources : manages
    resources ||--o{ resource_policies : governs
    resource_policies ||--o{ reservations : applies
    requests ||--o| reservations : proposes
    resources ||..o{ reservations : via_policy
    reservations ||--o{ allocations : obtains
    resources ||..o{ allocations : via_reservation
    resources ||--o{ resource_closures : blocks
    maintenance_tickets o|--o{ resource_closures : links_same_resource
    reservations ||--o{ custody_events : tracks
    memberships ||--o{ custody_events : records
    memberships ||--o{ maintenance_tickets : reports
    memberships o|--o{ maintenance_tickets : assigned
    campuses ||--o{ maintenance_tickets : locates
    resources o|--o{ maintenance_tickets : affects
    maintenance_tickets ||--o{ ticket_events : records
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
        text expected_digest
        text expected_type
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
        text service_identity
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
        integer http_status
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
    outbox_events o|..o{ notifications : logical_event_id
    outbox_events o|..o{ processed_events : logical_event_id
    memberships o|--o{ audit_events : acts
    memberships ||--o{ idempotency_records : commands
    memberships ||--o{ report_runs : requests
    scheduled_jobs ||--o| report_runs : executes
```

## Constraint register

The ER attributes mark primary and foreign keys. `UK` marks a single-column unique key. Composite keys retain their column order in the following register.

| Relationship | Composite foreign key and referenced key |
|---|---|
| Grant to role | Both grant tables use `(role_id, role_code) → roles(id, code)`. The platform code is generated and tenant grants reject that code. |
| Resource to department and laboratory | `(tenant_id, campus_id, department_id) → departments(tenant_id, campus_id, id)` and `(tenant_id, department_id, laboratory_id) → laboratories(tenant_id, department_id, id)`. A lab assignment requires a department. |
| Node execution to request and revision | `(tenant_id, request_id, instance_id) → workflow_instances(tenant_id, request_id, id)` and `(tenant_id, request_id, revision_id) → request_revisions(tenant_id, request_id, id)`. Both references must belong to the same request. |
| Reservation to policy | `(tenant_id, resource_id, policy_id) → resource_policies(tenant_id, resource_id, id)`. The selected policy is a revision of the booked resource. |
| Allocation to reservation | `(tenant_id, resource_id, reservation_id, slot) → reservations(tenant_id, resource_id, id, requested_slot)`. The allocation must use the reservation’s resource and exact interval. |
| Ticket to resource | `(tenant_id, campus_id, resource_id) → resources(tenant_id, campus_id, id)`. A linked resource must belong to the ticket’s campus. |
| Outage to ticket | `(tenant_id, resource_id, ticket_id) → maintenance_tickets(tenant_id, resource_id, id)`. A ticket-linked outage must use the ticket’s resource. A standalone outage can omit the ticket. |

| Area | Additional unique keys and checks |
|---|---|
| Institutions and identity | Unique institution slug, user `(issuer, subject)`, role code, and permission code. Role-to-permission mappings are unique per pair. Campus names are unique within a tenant. Department and club names are unique within a campus, and lab names within a department. Membership is unique per `(tenant_id, user_id)`. |
| Grants | Grants accept at most one campus, department, club, or lab scope. All four null values represent institution scope. Club-organizer grants require a club. The validity end must be after the start. A `NULLS NOT DISTINCT` key rejects duplicate grants for the same membership, role, scope, and validity window. |
| Workflows | Publications are unique on `(tenant_id, definition_id, number)` and revisions on `(tenant_id, request_id, number)`. There is at most one instance per request, one execution per instance, node, revision, and attempt, one task per execution and assignee, and one decision per task. State and decision values are constrained. Published graphs, request revisions, and decisions are insert-only for the runtime role. |
| Resources and bookings | Resource capacity is positive. Policy revisions are unique per resource and are insert-only for runtime. Each request has at most one reservation. A partial unique index limits each reservation to one active allocation. The partial GiST exclusion constraint prevents overlapping active allocations for the same tenant and resource. Booking intervals are finite, nonempty `[start, end)` ranges. |
| Maintenance | A ticket requires a resource or nonblank location. Assigned work requires an assignee, and resolved or closed tickets require resolution notes. An outage can have an unbounded upper end. `restored_at` records restoration and excludes restored outages from the allocation check. The calendar trigger serializes allocation and outage writes through the resource row. |
| Documents and reports | A document belongs to exactly one request, ticket, or report. Object keys are tenant-prefixed and unique within the institution. Ready documents require version, digest, byte count, and MIME type. Upload intents require positive expected bytes. A job can produce at most one report run. |
| Notifications and processing | Notification sequence and event ID are separately unique per tenant and recipient. Deliveries are unique per tenant, notification, and channel. Processed events are unique per tenant, consumer, and event ID. Jobs have tenant-scoped deduplication keys. Event IDs in consumer tables are logical references that survive outbox retention. |
| Audit and replay | Audit rows require one member actor or service identity. Audit target IDs are historical references, and audit rows are insert-only for runtime. Idempotency keys are unique per tenant, actor, operation, and client key. Stored HTTP status values must be between 100 and 599. |

## Tenant isolation and write concurrency

The 32 tenant-scoped tables use forced row-level security with `USING` and `WITH CHECK`. The institution table has a separate forced policy keyed by its ID. After checking active membership, the API sets `campusos.tenant_id` transaction-locally on the database connection. Unbound connections fail closed, and commit or rollback clears the binding before pool reuse. The runtime role is a non-owner without `BYPASSRLS`. A separate Flyway role owns the schema. Narrow identity functions handle account discovery and exact subject linking without giving the runtime role direct access to the global user table. Application authorization enforces member, role, and campus scope within the selected institution. [PostgreSQL row security](https://www.postgresql.org/docs/18/ddl-rowsecurity.html)

The mutable workflow definitions, requests, workflow instances, approval tasks, resources, reservations, and maintenance tickets carry nonnegative `bigint version` values starting at zero. Commands that accept an expected version compare it under a row lock or in the update predicate, then increment on success. Stale commands return a conflict. Publication and policy revision numbers identify immutable snapshots. Claim fences on jobs and outbox events serve a separate purpose.

Final approval uses the PostgreSQL allocation function to check the resource and attempt the insert in one transaction. The exclusion constraint handles booking races, and the trigger checks active outages while holding the resource row lock. Deactivating an allocation frees the slot and retains history. [PostgreSQL range constraints](https://www.postgresql.org/docs/18/rangetypes.html)

## Index choices

| Read path | Index and reason |
|---|---|
| Reviewer inbox | `approval_inbox (tenant_id, assignee_id, state, due_at, id)` gives tenant, reviewer, and state filters a common prefix, followed by deadline and a stable tiebreaker. |
| Resource catalog by campus and type | `resource_search (tenant_id, campus_id, type, id)` supports the filtered read and ordered ID lookup. Substring name search uses a different predicate. |
| Resource calendar | Active allocations use the GiST exclusion index on tenant, resource, and slot. `closure_calendar` uses GiST on the same fields for outage overlap lookups. `reservation_calendar` covers tenant, resource, and state lookups. |
| Maintenance board | `ticket_board (tenant_id, state, due_at, id)` supports queue reads. `ticket_assignee` adds the assignee scope. `ticket_history (tenant_id, ticket_id, seq)` supports ordered history for one ticket. |
| Audit history | `audit_timeline (tenant_id, occurred_at DESC, id)` gives bounded timeline queries a tenant and recent-time index. |
| Ready jobs and outbox | `jobs_ready` and `outbox_ready` are partial indexes on pending rows, ordered by tenant, eligible time, and ID. |
| Notification center | The unique recipient-and-sequence key supports recent pages. `notifications_unread_by_recipient (tenant_id, recipient_id) WHERE read_at IS NULL` keeps the unread count and mark-all predicate focused on unread rows. |

Equality filters on the leading B-tree columns limit the range PostgreSQL needs to scan. Partial indexes have fewer entries when the qualifying rows are sparse, and queries must imply the index predicate. See the [measured unread query comparison](DATABASE_VERIFICATION.md) for the actual plan change and reproduction command. [PostgreSQL multicolumn indexes](https://www.postgresql.org/docs/18/indexes-multicolumn.html) · [PostgreSQL partial indexes](https://www.postgresql.org/docs/18/indexes-partial.html)
