# CampusOS project status

**Phases 1 through 7 approved. Phase 8 is ready for review.**

## Phases 11.10–11.13 — bulk enrolment and attendance

V17 adds college-scoped CSV onboarding for new members. Institution administrators can preview a file, download row errors, explicitly confirm HOD grants and cancel pending invitations. A matching verified Keycloak login within 30 days activates a membership, role and optional section in one transaction. Importing never creates a Keycloak password, sends an email or changes an existing membership. Colleges must provision their own identity provider accounts. College IDs are unique within the college and appear in personal profiles and class registers.

V18 adds subject links to new timetable sessions and records section changes from migration onwards. Existing enrolments are backfilled at migration time. Schedulers choose a current subject to fill the instructor and section automatically. Unlinked sessions and examinations do not count. Faculty use Timetable after class starts. Each class or practical counts once. Registers can be saved as drafts. Submission freezes the correction deadline at 24 hours from first submission. A saved register retains its class list. Students see their own submitted counts and weighted overall percentage for the current semester on Overview. Reassigning or archiving a subject stops the former instructor from opening that register. Review future sessions separately.

Configurable weighting, attendance appeals, HOD reports, direct identity-provider provisioning, invitation delivery and native XLSX upload remain future work.

## Phase 11.9 — self-service profiles

Students, faculty and department heads can edit their own preferred name, contact email, phone and academic interests in Profile & settings. These optional details are specific to their college membership. The contact email is unverified and has no effect on login, recovery or notification delivery. Registered identity, role grants, home campus, department and section placement remain managed by the college. Current enrolments supply the student’s section, advisor, academic year and semester.

V16 stores private fields separately from faculty office location and hours. Office details are shared only when an instructor opts in and the viewer is enrolled in a current subject taught by that instructor. Private fields are excluded from audit labels and subject responses. The profile endpoint derives ownership from the signed-in membership. Database policies enforce the same boundary and revisions prevent stale saves.

## Phase 11.8 — subjects and faculty allocation

V15 stores section-specific subject offerings for the batch's current academic year and semester. Department heads allocate subjects, change instructors and archive offerings in Subjects. Active subject codes are unique per section and term. Changes are audited and notify the instructors. A faculty grant alone permits viewing only assigned subjects and their current class lists. Students see subjects for their enrolled sections. Administrators manage Student enrolment, which places students into sections. Administrative privileges alone do not grant access to class lists.

Timetable sessions and subject allocations remain independent. Changing the instructor or archiving a subject leaves existing room holds and teaching sessions intact. Check Timetable separately. The class list reflects current enrolment. It is unsuitable for reconstructing historical attendance. Individual electives, course materials, coursework submission, attendance and marks remain future work.

## Phase 11.7 — teaching timetable

V14 adds tenant-isolated teaching sessions. HODs and administrators can publish classes, practicals and exams in their scope. A single series covers one section, instructor, room and weekday for up to 26 weeks. The scheduler selects holiday exceptions manually. Publishing runs in a single transaction and checks room capacity against current enrolment, other bookings, closures and timetable conflicts. The room is reserved immediately. Final workspace allocation also checks the timetable.

Students see their current section and faculty see their teaching assignments. Moving a student to a new section changes their visible timetable, including past weeks. Faculty receive inbox updates. Schedulers can cancel a future session or the remaining series. To reschedule, cancel and publish again.

### Planned student records

For exams, configure assessments, maximum marks and grading rules per college. Separate draft entry, review and release. Students should see only their own published results. Cover cross-college access, role revocation and corrections with automated tests before release.

## Phase 11.6 — academic and event bookings

The workspace request form supports classes, lab practicals, examinations and events with attendance and an optional class section. The server limits section choices to the resource department and active grants. Students see their own enrolled section. Submission captures the section label and semester in the request revision so clarification and later academic edits preserve the original context.

The form checks calendar entries and suggests up to three same-type venues on the same campus. A suggestion can change the approval route. No slot is held while a request is pending. For structured bookings the server checks expected headcount at submission and again under the resource lock during final allocation. Recurring teaching sessions use the timetable.

See the [manual role tests](docs/ROLE_TESTING.md). Browser coverage includes a capacity reduction during review, clarification and resubmission, unauthorized sections, a switch to another lab, and the repair lifecycle.

## Phase 11.4 — college-defined academic structure

V13 adds three tenant-isolated tables for department settings, academic units and current enrolments. The [academic setup guide](README.md#configure-your-own-college) describes the administrator workflow. Campus administrators manage the programme, branch, batch, section and student assignments within their scope. Institution administrators can designate a department head and configure role-specific staged booking policies. Review assignment checks current grants and excludes the requester. Changes apply to new tasks. Automatic reassignment of pending tasks and cross-department approval chains remain future work.

## Phase 11 in progress — department demo and approvals

The [Alder demo](README.md#try-the-cse-lab-approval) adds ten fictional accounts with scoped grants. The Robotics Lab and Computer Lab use a department workflow with separate faculty and HOD decisions. The resource policy selects the required workflow in the form and the API checks it under the resource lock. Existing bookings retain their original policy and workflow version.

In a disposable Compose project, both department browser checks and the workspace regression passed in Edge. The checks covered all ten sign-ins, administration and audit access, resource management across departments, the required approval sequence, rejected attempts to select another workflow, request privacy and cancellation. Replaying fixtures preserved a revoked grant, a disabled membership, an existing allocation and a later policy edit. The department fixture configures the two lab policies through SQL. The Academics tab now supports changing staged booking routes without editing these fixtures.

## Phase 11 in progress — workspace navigation and overview

The desktop sidebar remembers its collapsed state on this device. The mobile drawer restores keyboard focus when dismissed. The institution selector, search and notification inbox stay available in the top bar. The overview uses the existing profile and overview APIs to show personal submissions, eligible reviews, visible tickets, unread notifications and seven days of request activity. Reviewers with pending tasks see those first. The dashboard links to the existing forms, calendar and detail screens.

The resource count represents active catalog entries. Availability still depends on the selected time and final allocation. Maintenance shows a preview because the underlying ticket list is capped. This increment keeps the existing React components, CSS and polling, with no dependency or API changes.

| Verification on the local demo | Observed result |
|---|---|
| Production build | TypeScript and Vite passed with Node 24.24.0. The rebuilt Compose web service was healthy. |
| Playwright in Edge | All 12 checks passed with one worker and all optional suites enabled. The workspace test now checks sidebar persistence, keyboard interaction, mobile focus restoration and role-specific counts. |
| Additional browser checks | Reviewed light and dark layouts at widths from 320 to 1390 pixels. Verified quick actions, a ticket link, retry after a simulated 503 and separation of Alder and Birch data. |

Remaining Phase 11 work includes refreshing availability after booking conflicts, refining the other screens and running a broader keyboard and accessibility review. This increment does not change the [roadmap](docs/ROADMAP.md) review status of earlier phases.

## Phase 8 delivery

Implemented maintenance ticket intake, dispatcher and technician screens, SLA tracking and ticket-linked resource outages. The implementation handoff records 14 passing Java tests and a successful frontend production build.

The maintenance browser test passed against the local Compose stack. It exercised technician eligibility, repair and reopening history, SLA breach visibility, and dispatcher verification. An outage flagged an existing confirmed booking and blocked a new overlapping booking with HTTP 409. Restoring availability cleared the impact flag and a new booking succeeded.

**Review gate.** Phase 8 awaits approval before Phase 9.

## Phase 7 delivery

Members can search the resource catalog, inspect booking limits and view a campus-time calendar of booked intervals and outages. A request pins the resource policy and workflow publication at submission. Pending reviews consume no capacity. Final approval locks the resource and attempts one exclusive allocation. The decision, reservation result, audit event, outbox record and idempotency result commit together.

| Check | Observed result |
|---|---|
| 100 competing requests | Six signed-in reviewer sessions sent 100 final approvals for the same resource and interval. One returned HTTP 200 and 99 returned HTTP 409. PostgreSQL retained all 100 decisions, one active allocation, one confirmation audit event and one confirmation outbox event. A replay of a losing command returned its original conflict. |
| Boundaries and policy revisions | An adjacent booking succeeded. Cancelling the winner released the interval for another request. Tightening the duration limit rejected a new submission while previously submitted requests retained their original policy. |
| Outage conflicts | The calendar exposed only interval and availability type. An outage preserved the existing booking and recorded its impact. A new booking inside the outage failed even after cancellation of the affected reservation. A booking starting at the outage's end succeeded. A concurrent outage and final approval produced a result consistent with their commit order. |
| Rollback and custody | Injecting an outbox failure during final approval rolled back the decision, allocation and audit write. Retrying the command succeeded. Checkout, damage and return each recorded a custody event. |
| Verification environment | All 13 Java tests passed on native PostgreSQL 18.7 and 15.17 using Java 25. The TypeScript/Vite production build passed. The authenticated booking and workflow tests used Edge, Keycloak 26.6.1 and PostgreSQL 18.7. Docker Desktop returned an engine error, so the services ran directly on loopback. |

**Pilot policy.** Capacity describes the resource. Each confirmed booking occupies the whole resource. Opening hours use the campus time zone and booking commands require explicit offsets. An owner or scoped manager can cancel a pending or confirmed reservation. Managers record custody and fixed-interval outages. Outbox delivery and the maintenance ticket lifecycle have later delivery gates. [Local review instructions](README.md#review-a-reservation)

**Review outcome.** Phase 7 was approved for progression to Phase 8.

## Phase 6 delivery

Administrators can edit a workflow graph, save a draft and publish an immutable numbered version. Members can submit requests, follow their timelines and revise returned requests. Reviewers can approve, reject with a reason or return an assigned task. A missing reviewer leaves the request waiting. After staffing the role, an institution administrator can retry assignment from the inbox.

| Verification | Observed outcome |
|---|---|
| Graph validation | jqwik exercised 80 generated graph and back-edge cases. Focused tests covered MATCH and ELSE routing, missing branches, duplicate nodes, invalid condition values and invalid reviewer rules. |
| Publication and revision history | Publishing against a stale draft version returned 409. The database runtime role could not update a publication. A returned request created a second submission revision and stayed on version 1 after version 2 was published. |
| Concurrent decisions | Four independent PostgreSQL connections submitted two competing command keys. The winning command and its replay returned the completed result. The other two attempts received conflicts. One decision and one corresponding audit event committed. |
| Browser | Two isolated Edge sessions signed in through Keycloak. An administrator created, edited and published the workflow. A reviewer returned the first request and approved its revision. The browser showed that request completing on version 1 and a fresh request completing directly on version 2. |
| Builds and environment | All 12 Java 25 tests passed against an isolated PostgreSQL 15.17 database, with zero skips. The unstaffed-review test assigned the waiting node after a reviewer became available and recorded the rejection. The TypeScript/Vite production build used the regenerated API schema. Docker Desktop's Linux engine timed out, so verification used native PostgreSQL and Keycloak 26.6.1 on loopback. A PostgreSQL 18 Compose run remains unverified for this phase. |

The editor accepts graph JSON. The pilot evaluator supports single-review tasks, purpose equality and inequality conditions, and the COMPLETE action. Department workflows use the department's campus for campus review routing. Club reviews use the club on the submission. [Local workflow review instructions](README.md#review-a-workflow)

**Review outcome.** Phase 6 was approved for progression to Phase 7.

## Phase 5 delivery

The Administration screens manage campuses, departments, clubs, laboratories, memberships and scoped role grants. Flyway V7 adds home-campus membership assignment and grant revocation history. Each change checks the selected institution, active membership and current delegation, then records an audit event in the same transaction.

| Verification | Observed outcome |
|---|---|
| Admin screens | A fictional administrator signed in through Keycloak with a password and one-time code, created a campus and member, then issued and revoked a laboratory grant through the browser. |
| Cross-campus access | Reducing the caller's authority to one campus during the session immediately limited the directory. Requests to edit the other campus, create a club there, change a membership or grant a role across campus boundaries received 403. |
| Grant limits | Tested all nine assignable roles. The API rejected self-grants, invalid scope types, duplicates, institution and platform administrator appointments, and a write without CSRF. A two-day campus delegation could issue a one-day operational grant. It could not issue a permanent grant or appoint another campus administrator. PostgreSQL contained ten grant-issue audit events for the test institution. |
| Regression | Java verification against PostgreSQL and the TypeScript production build passed. All eight browser checks passed against the local stack with identity, revocation and administrator checks enabled. |

**Policy for review.** Memberships have one fixed home campus. Institution administrators manage memberships and may appoint campus administrators, heads of department and auditors. Campus administrators may delegate operational roles within their campus and expiry. Platform and institution administrator appointments are provisioned separately. The [review instructions](README.md#review-the-administration-screens) describe both local administrator scopes.

**Review outcome.** Phase 5 was approved for progression to Phase 6.

## Phase 4 delivery

The browser signs in to Keycloak through Spring Security's confidential OIDC client. The application rotates the session ID at login, keeps tokens server-side, and accepts a Secure, HttpOnly, SameSite=Lax session cookie scoped to /api. CSRF protects institution selection and logout. The switcher lists active memberships for the verified issuer and subject. The workspace rechecks membership, binds the selected tenant transaction-locally, and reads its campuses under PostgreSQL RLS.

| Verification | Observed outcome |
|---|---|
| Browser login and session | Real Keycloak callback succeeded. Session ID changed, cookie attributes matched, and replaying the old cookie after logout received 401. |
| Tenant switching | Alder and Birch returned their own campuses. Cedar was absent from the picker and a direct switch was denied. Stale selections and workspace headers received 409. Revoking membership during a live session blocked its next workspace request. |
| CSRF | Missing and invalid tokens on switching received 403 and left the selection unchanged. Logout without a token also received 403. |
| Account lifecycle | The privileged realm fixture reached OTP enrollment before an application session was granted. A fictional user reset its password through the local mailbox and signed in again. With no CampusOS profile, its account request received 403. |
| Database and builds | Flyway V6 installed the restricted membership lookup. PostgreSQL verification passed all 9 Java tests, including disabled identity, issuer mismatch, expired membership and suspended institution checks. The TypeScript/Vite production build passed. |

The [setup and test commands](README.md) cover the opt-in fictional fixtures and the seven browser smoke tests. Local development uses a single API instance with a 30-minute idle timeout. Restarting it ends its sessions. Keycloak uses a disposable development store and password recovery stays in the loopback mailbox. Deployment with external HTTPS, shared sessions and institutional mail remains future work.

**Review outcome.** Phase 4 was approved for progression to Phase 5.

## Phase 3 delivery

Applied the [five Flyway migrations](backend/src/main/resources/db/migration) to the existing local development volume. The live catalog contains 39 domain tables and 11 role definitions. A dedicated migration login owns the schema. The API uses a separate non-owner login. Both logins lack superuser and BYPASSRLS privileges. The [physical design notes](docs/DATA_MODEL.md) explain the constraints, grants and transaction-local tenant setting.

| Verification actually run | Result |
|---|---|
| Migration and upgrade | Created V1–V2 in an empty verification schema, inserted two fixture institutions, upgraded through V5, validated and replayed with zero additional migrations. The live V5 schema also validated and replayed successfully. |
| Tenant boundaries | Forced RLS on all 32 tenant-keyed tables and on institutions. The runtime login saw zero institution rows without context, lost context on commit and rollback, could neither read nor update a foreign campus, and received errors for an out-of-tenant write and a mismatched composite FK. Global user data, platform audit and migration history were inaccessible to that login. |
| Booking constraints | 100 distinct reservations competed for one interval on 16 worker connections. Exactly one allocation committed and 99 attempts returned SQLSTATE 23P01. Adjacent intervals succeeded. Empty, non-half-open and unbounded booking intervals were rejected. Releasing an allocation permitted rebooking. |
| Outages | An outage overlapping existing bookings preserved their allocations and blocked a new one. An uncommitted outage held the shared resource lock against a second connection. After the outage committed, the booking retry received a closure conflict. |
| Query plan | Seeded 4,000 synthetic resources and analyzed a ten-row campus/type lookup as the tenant-scoped runtime login. PostgreSQL selected an index-only scan on resource_search. The verification profile captures the actual plan in `.local/evidence/phase3-resource-plan.json`. |
| Regression | Maven verification with PostgreSQL passed all 8 tests with zero skips. The existing three browser smoke tests passed against the migrated stack. PostgreSQL, API and web passed Compose health checks. |

**Review boundary.** RLS assumes a trusted caller has already established the permitted tenant. Phase 4 adds principal-to-membership validation and application sessions. The booking race exercised SQL transactions. HTTP 409 handling, atomic workflow/audit/outbox commands and the full API load test belong to Phase 7 and later verification. The plan above describes one seeded query, not an API latency benchmark.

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

The Phase 2 Flyway fixture and OIDC client are compatibility probes. The tests exercised the recorded versions on this Windows/Docker Desktop host.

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
