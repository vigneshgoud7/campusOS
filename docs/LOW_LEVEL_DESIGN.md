# Commands, consistency and failure behavior

## Request boundary

An MVC filter accepts or generates a bounded correlation ID. The OIDC backend uses authorization code with PKCE, state and nonce. Map a Keycloak identity by issuer and subject. Rotate the session after login, store tokens server-side, and use Secure, HttpOnly, appropriately scoped SameSite cookies. Require CSRF tokens on cookie-authenticated mutations, including switching institutions. Use MFA for privileged accounts. For integration clients verify access token signature, issuer, audience, expiry and scopes.

Resolve the selected institution from server-side session context, bind the principal and candidate tenant transaction-locally, then verify current membership and institution status before touching protected objects. A narrowly scoped self-membership lookup bootstraps sign-in and switching. Enforce actor, object, assignment, scope, permission and current state in application services. Enforce the same filters before pagination, counts and exports. On a switch, invalidate outstanding UI queries, reset tenant caches and reconnect SSE. Bind active-tenant identity to each browser command and reject stale-tab commands after a switch. Recheck authorization on SSE delivery and close revoked sessions.

Use constructor injection, DTO records and explicit mapping. Controllers validate format and translate domain outcomes. Public application services own transactions. Domain methods validate transitions. Repositories are package-private. Bind SQL parameters and allowlist filters, sort keys, action handlers and workflow expressions.

## API contracts

All routes below are relative to `/api/v1`. A list returns items and a bounded next-page cursor with a stable ID tiebreaker. Route-specific DTOs exclude internal notes, provider credentials and hidden resource details.

| Route | Input, output and authority |
|---|---|
| GET /me · POST /me/active-institution | Return own permitted memberships or switch to an active one. |
| GET /resources · GET /resources/{id}/availability | Catalog filters, campus, permitted dates and masked intervals. Calendar returns timestamps with offsets and a campus zone. |
| POST /workflows/{id}/publish | Expected draft version and graph. Return immutable publication ID and sequence number. |
| POST /requests | Template, purpose, resource, requested interval and idempotency key. Return 201 with request, bound version and state. |
| POST /tasks/{id}/decisions | Expected version, decision and reason. Return updated task/request or an allocation conflict. |
| POST /requests/{id}/resubmissions · POST /reservations/{id}/cancel | Authorized owner and expected version. Create a snapshot revision or release active capacity and record history. |
| POST /tickets · POST /tickets/{id}/transitions | Category, location/evidence or transition, assignee and reason. Return ticket version and authorized timeline. |
| POST /documents/uploads · POST /documents/{id}/finalize | Parent ID, expected type, size and digest. Issue bounded upload intent, then 202 for validation. Download requires fresh authorization. |
| GET /notifications · GET /events | Paginated inbox and tenant/recipient-bound SSE stream with last-event cursor and resync path. |
| GET /audit-events · POST /reports | Filter scoped history or start authorized report. Return 202 with job location and check scope again at download. |

Return RFC 9457 problem details with type, title, status, safe detail, instance, correlation ID and field errors where appropriate. Use 400 for malformed JSON, 401 for expired login, 403 for denied actions, 404 for concealed resources, 409 for stale versions, slot conflicts or mismatched idempotency fingerprints, 422 for invalid semantics and 429 with retry guidance for quotas. OpenAPI specifies security, pagination, errors and examples. Generate the TS client and check a clean regeneration in CI.

## Decision and allocation transaction

```mermaid
sequenceDiagram
    actor Head as Department head
    participant API as Command coordinator
    participant W as Workflow
    participant R as Reservation
    participant DB as PostgreSQL
    Head->>API: Decide task with key and expected version
    API->>DB: Begin, bind tenant, claim command key
    API->>W: Verify reviewer, lock instance and task, decide
    W-->>API: Final review complete for booking
    API->>R: Try allocation in this transaction
    R->>DB: Lock resource, recheck hours, policy and closures
    R->>DB: Insert active interval within savepoint
    alt Slot obtained
        API->>DB: Confirm reservation and request, audit, outbox, key outcome
        DB-->>API: Commit
        API-->>Head: Confirmed
    else Interval unavailable
        API->>DB: Persist decision, allocation conflict, audit, outbox and key outcome
        DB-->>API: Commit
        API-->>Head: 409 with request state and refresh link
    end
```

Use a unique key on tenant, actor, operation and client key. Claim it in the same transaction. A second caller waits for the first commit, compares a canonical body/target fingerprint and returns the stored result if still authorized. Rollback releases the claim. Persist terminal conflicts as well as successes. Define retention longer than the supported retry window. Unexpected failures roll back the whole transaction.

With READ COMMITTED, two MVCC snapshots can both find a free slot. Serialize all policy, closure and allocation writers on the same resource row, then recheck under lock. The database exclusion constraint independently rejects overlapping active bookings. Restrict the allocation insert to JDBC on the transaction-bound connection. A JDBC savepoint permits recovery from SQLSTATE 23P01 on the named exclusion constraint before recording a conflict. Propagate all other unexpected database failures. Translate the persisted conflict to HTTP **after** commit so exception handling cannot undo the decision. Adjacent intervals such as [10:00,11:00) and [11:00,12:00) coexist. Require finite instants with explicit offsets and validate campus IANA zone around DST gaps/folds.

**Proposed outage policy.** Store closures separately and serialize closure changes with that same resource lock. Accept an outage immediately, flag overlapping existing bookings for dispatcher contact, append an impact event and notify affected users. Preserve existing bookings and their history until explicitly rebooked or cancelled. For safety-critical closures the check-out path also denies use. A repair can close one outage while another remains in effect.

## Versioned approvals

Publish validates one START, at least one END, unique node IDs, valid edges, reachability from START and a path to END from every node. START has no inbound edges, END no outbound edges. Core REVIEW and ACTION have one successor. CONDITION has typed, deterministic cases with a fallback. Reject cycles by topological sort in O(V+E). Validate reviewer resolution rules, whitelisted action types and typed comparisons. At runtime block and surface an unstaffed review queue for reassignment. Never silently advance.

Publish under an expected draft version. Insert a new immutable graph and atomically update the active publication. Submission pins the graph and a validated payload revision. Save rule inputs, path, resolved assignee and policy reference for explanations. Use typed handler strategies and explicit state transitions. Lock the instance first, then task, check expected version, assignee eligibility and separation of duties, insert one decision, update execution and instantiate next task once. Return for clarification ends that review attempt. An authorized resubmission creates a new snapshot revision and a fresh review attempt under the same publication. Old decisions remain attached to their original revision.

```mermaid
stateDiagram-v2
    [*] --> Draft
    Draft --> Submitted
    Submitted --> InReview
    InReview --> Returned
    Returned --> Submitted: resubmit
    InReview --> Rejected
    InReview --> Cancelled: policy permits
    Returned --> Cancelled
    InReview --> ApprovalComplete
    ApprovalComplete --> Completed: no booking
    ApprovalComplete --> Allocating: booking
    Allocating --> Confirmed
    Allocating --> AllocationConflict
    InReview --> Expired: explicit deadline policy
```

After a slot conflict the requester can submit a new interval for re-review. Advanced parallel groups pin a distinct eligible reviewer set. Proposed ALL requires every approval and fails on first rejection. ANY succeeds on first approval and fails when all reject. Lock group state before recording the decisive outcome. Supersede remaining tasks atomically, counting each reviewer once. Return suspends the group and invalidates outstanding attempts. A delegate must be eligible, within an audited grant window and distinct from a prohibited self-approver. Deadline jobs escalate to a replacement or supervisory queue.

## Maintenance, evidence and analytics

OPEN → TRIAGED → ASSIGNED → IN_PROGRESS → RESOLVED → CLOSED. Dispatchers triage, set severity and deadline, assign eligible technicians and authorize closure after review. Technicians can start assigned work and resolve with notes. A dispatcher can return RESOLVED or CLOSED through REOPENED to TRIAGED. Cancellation before closure requires authority and a reason. Every transition checks version and writes a ticket event with actor, prior/new state and timestamp. Coordinate outage creation/release with reservation in one transaction. Start the pilot SLA on elapsed time and store the computed due instant. Business-hour calendars need institutional policy.

Upload private objects to unique tenant-prefixed quarantine keys under short-lived scoped intents. Pin object version/checksum at finalization, verify actual content, size and type, then scan. Make only the exact approved bytes available from a distinct protected key. Failed scans stay inaccessible. Reauthorize parent access on download, set short expiry and reconcile orphaned objects. [OWASP file upload guidance](https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html)

Scope reporting before aggregation. Utilization divides confirmed allocated minutes within eligible open intervals by eligible open minutes after subtracting the union of closures. Show unavailable when denominator is zero. Report median/p95 review time by outcome, overdue open tickets, resolution duration, SLA compliance and department workload. Record projection watermark and export filters. Retain redacted, append-only audit evidence. Privileged changes include access grants, publications, support access and exports.

## Failure and recovery contracts

| Failure point | Recovery and observable evidence |
|---|---|
| Database-backed worker stops | Periodic poll claims due events/jobs by tenant using SKIP LOCKED and expiring leases. Reclaim expired leases, compare fencing token on completion. Show oldest pending age. |
| Broker unavailable or route missing | Persistent message, durable queue, mandatory routing and publisher confirm. Handle unroutable returns before marking sent. Release for capped exponential backoff with jitter. API commit remains intact. |
| Publisher dies after confirm | Republish same event ID. Unique tenant/consumer/event processed record and local effect commit together. Acknowledge only after commit. |
| Consumer dies before ack | Redelivery repeats dedup check. Unique event/recipient/channel protects delivery records. Track redelivery and dead-letter count. |
| Email timeout | Retry with provider idempotency when supported. Ambiguous sends require reconciliation. Store last outcome and attempts. Pause failing provider using timeout and circuit breaker. |
| Poison message or expired deadline job | Bound attempts, retain dead letters with redacted cause and tenant. Authorized operator replays same ID after repair. Escalation uses a unique job key and rechecks task state. |
| SSE interruption | Resume from authorized cursor or refetch durable inbox. UI updates only after committed state is visible. |

Version event envelopes with event ID, tenant, type, schema version, aggregate ID/version, timestamp, correlation ID and minimal payload. Jobs acquire an active tenant from a restricted control-plane list, then process inside tenant-bound transactions. A new message cannot choose arbitrary object scope. Enforce bounded worker pools and prefetch. Use one durable publication path per event. [RabbitMQ acknowledgements and confirms](https://www.rabbitmq.com/docs/confirms)
