# Product requirements and software requirements specification

## Pilot and success criteria

Start with a single department at fictional Alder Institute. Use fictional Birch College as an independent tenant from the first isolation test. Lost ownership, conflicting calendars and unresolved outages are pilot hypotheses. Ask a requester to locate the next approver, a reviewer to explain a rejection, and a dispatcher to locate overdue repairs. Observe whether each can finish without developer help. Collect feedback before expanding to other departments.

The institution is the tenant. A user may join several institutions and hold multiple time-bounded grants within one. A campus, department, club and laboratory provide narrower scopes. Resources can include classrooms, labs, seminar halls, auditoriums, projectors, equipment and sports facilities. Academic records, attendance, payroll, tuition, clinical records, surveillance and unrestricted messaging fall outside the product boundary.

## Users and authority

| Actor | Permitted work and boundary |
|---|---|
| Platform administrator | Provision or suspend institutions and inspect health and usage metadata. Support access to content would require a separate approved, expiring, audited grant. |
| Institution administrator | Maintain hierarchy, memberships, delegated grants, policies, workflow publications, reports and retention within the institution. |
| Campus administrator | Manage assigned campus operations and local managers within delegated limits. |
| Head of department | Review assigned departmental tasks, escalation queues, departmental policy and workload. |
| Faculty | Submit requests, view personal calendar and decide assigned reviews within scope. |
| Student | Browse permitted resources, submit and track own requests, report damage, supply evidence and cancel when eligible. |
| Club organizer | Submit and track event, venue and equipment requests on behalf of an explicitly authorized club. |
| Resource manager | Manage assigned resources, opening hours, limits, closures and equipment custody. |
| Facilities dispatcher | Triage, prioritize, assign, escalate and reopen tickets within assigned area. |
| Technician | Acknowledge assigned work, update progress, attach evidence and record a resolution. |
| Auditor | Read explicitly authorized history and aggregates. Export requires its own permission. |

## Functional acceptance baseline

IDs follow blueprint chapter 7. C denotes the core release and A denotes advanced delivery.

| ID | Capability and observable acceptance |
|---|---|
| FR-01 C | Sign in and recover accounts via Keycloak. Switch only to a current membership. Disable a member or revoke a grant and the next protected operation reflects that change, including live updates. |
| FR-02 C | Create campuses, departments, clubs, labs, members, scoped grants and configurable resources. A campus admin cannot grant outside their scope. Reject an attempted link from Alder equipment to a Birch lab. |
| FR-03 C | An authorized admin drafts, validates and publishes an approval graph through an API-backed editor. Reject cycles, unusable branches and missing reviewer rules. Editing a published workflow creates a new version. |
| FR-04 C | Support event permission, lab reservations, hall bookings, borrowing, club activities and departmental requests using definitions. Pin snapshot and version, assign reviewers, record reasons, return, resubmit, cancel or complete. Two simultaneous decisions advance a task once. Hide reviewer-only notes from requesters. |
| FR-05 C | Search catalog and view masked calendar, opening hours and booking limits. Pending requests consume no exclusive capacity. Race 100 different eligible requests on a free slot. Exactly one succeeds in a healthy run, others receive 409, and the winner has a matching audit and outbox record. |
| FR-06 C | Release a cancelled booking in the same commit. Track checkout, return and damage. An outage prevents new bookings over its interval. Adjacent bookings may share an endpoint. |
| FR-07 C | Accept location or resource, description, category and evidence. Track priority, severity, assignee, SLA, transitions, escalation, reasons and resolution. Reject a technician editing someone else's ticket. Reopen with history intact. |
| FR-08 C | Authorize upload intent and final download against the parent record. Quarantine, validate and scan. Reject invalid objects, expire abandoned uploads and clean orphaned files. |
| FR-09 C | Persist inbox items, unread counts and preferences. Deliver critical email, booking/decision/maintenance notices, reminders and report readiness. Reconnect SSE and recover missed items. Retrying one event yields one inbox item per recipient. |
| FR-10 C | Show scoped audit history, utilization, approval duration, maintenance SLA and workload. Apply the same permissions to totals, search, CSV export jobs and downloads. Audit privileged reads and exports. |
| FR-11 A | Parallel reviews use explicit ALL/ANY joins, time-limited delegates and durable escalation. A restart preserves deadlines and a late decision cannot reopen a completed join. Add a visual DAG editor with a keyboard alternative. |
| FR-12 A | Expand recurrence in the campus zone within a bounded horizon. Waitlists, expiring holds, pooled capacity and atomic multi-resource bookings each get dedicated rules. Solver suggestions must pass all ordinary allocation checks. |
| FR-13 A | Validate scoped integration JWTs, import rows with per-record results, deduplicate retries and restrict signed webhook destinations. Real directory, calendar and ERP access depend on institutional approval. |

## Experience shared across features

Provide landing/demo, sign-in callback, profile/settings, institution switcher, role dashboard, authorized global search, notification inbox, request form and timeline, approval inbox, resource tables/calendar and equipment custody, maintenance board and technician queue, document center, access settings, workflow editor, analytics and audit explorer. Use responsive light/dark layouts, collapsible navigation, accessible labels, visible focus, non-color status cues, keyboard controls and calendar/chart list alternatives. Offer loading skeletons, empty states, actionable validation and confirmation for destructive transitions. Preserve safe form input on conflict and refresh alternate slots. A successful submission shows **in review** until the authoritative outcome arrives.

## Non-functional acceptance

| ID | Target | Evidence required |
|---|---|---|
| NFR-01 Correctness | Zero overlapping active exclusive allocations and zero duplicate transitions | Real PostgreSQL race tests, rollback injection, replay and adjacent-slot cases |
| NFR-02 Isolation | Zero observed cross-institution access | Two-tenant and within-tenant negative cases on every list, detail, mutation, aggregate, file, export, job, cache and SSE path |
| NFR-03 Latency | Common reads p95 <300 ms and ordinary writes p95 <800 ms | k6, 50 concurrent users, 10,000 seeded resources. Exclude file transfers and report execution. Publish workload mix, timeouts, failures, warm-up, sample count, hardware, versions and pool sizes. |
| NFR-04 Delivery | Commit-to-inbox visibility p95 <5 seconds under declared healthy load | Correlate persisted event and inbox timestamps, measure SSE observation separately. Repeat after broker and worker recovery. |
| NFR-05 Recovery | Pilot RPO ≤24 h and RTO ≤4 h | Nightly encrypted off-host backups of DB, private objects and identity configuration. Restore into isolation and verify login, bookings, file checksums and event replay. |
| NFR-06 Usability | WCAG 2.2 AA target and independent completion of core flows | axe, keyboard and pilot task walkthroughs including conflict and clarification |
| NFR-07 Maintainability | Repeatable build and local startup, explicit module contracts | Clean checkout, locked dependencies, CI, migration and architecture tests, generated API client |
| NFR-08 Privacy | Synthetic demo data, minimal personal data, controlled retention and export | Review fields, logs, backups, deletion schedule, export authorization and access audit before pilot |

## Release boundaries and unresolved policy

Core includes a form-based workflow editor, exclusive bookings, single-resource requests, basic deadline tracking, CSV reports and a DB-backed notification worker. The requested RabbitMQ phase follows a working outbox. Redis shared sessions enter when replicas need them. Advanced work includes visual editing, delegated/parallel approvals, durable scheduled escalation, recurring reservations, solver, comparison dashboards, Excel/PDF reports, bulk import and SSO federation. Optional experiments include offline drafts, localization, collaboration/presence, replay analytics and Kubernetes. Each extension needs a concrete user or operating requirement.

Validate sensitive self-approval exceptions, grant delegation limits, campus hours and zones, cancellation windows, closure handling for existing bookings, SLA clocks/holidays, escalation recipients, upload limits, retention, integration access and hosting budget with a campus owner. Pilot defaults in the LLD are design proposals. A successful demo establishes engineering behavior under its test conditions. It cannot establish institutional adoption or production capacity.
