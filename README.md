# CampusOS

CampusOS is an institutional workflow and resource reservation platform. The local workspace includes request tracking, resource scheduling, approvals, maintenance, notifications, and role-scoped administrative views. The [design index](docs/README.md) and [project status](PROJECT_STATUS.md) describe the product and its delivery milestones.

## Start locally

Use Docker Desktop with the Linux engine and Compose v2. Run these commands from the repository root in PowerShell. The first build downloads pinned dependencies and images.

```powershell
./infrastructure/init-local.ps1
docker compose up -d --build --wait
docker compose run --rm local-fixtures
```

Open [CampusOS](http://127.0.0.1:18080) and choose **Check again**. The screen should show **PostgreSQL connected**. The [OpenAPI contract](http://127.0.0.1:18081/v3/api-docs) and [Swagger UI](http://127.0.0.1:18081/swagger-ui/index.html) are exposed on loopback for development. PostgreSQL listens on the Compose network. The app uses a dedicated login with limited privileges.

The initializer generates independent random passwords in a Git-ignored root `.env` and preserves an existing file. With another shell, copy `.env.example` to `.env` and fill each field with a separately generated secret before starting. Keep this file with the local data volume. Changing a password in the file alone cannot update an existing database role. To stop the services and keep PostgreSQL data, run `docker compose down`.

### Test the role dashboards

Follow the [role-by-role walkthrough](docs/ROLE_TESTING.md) for sign-in, booking reviews, maintenance handoffs, scope checks and cleanup.

### Configure your own college

Flyway V13 starts with empty academic tables. Only the optional local fixture job creates the example departments and demo accounts. For an existing institution, sign in as an institution administrator. The local demo uses `local-admin` and the code from `./infrastructure/admin-code.ps1`.

1. In **Administration → Organization**, create a campus and add the departments your college offers.
2. For individual changes, use **Members** and **Role grants**. For a new intake, set up the academic structure first and then use **Bulk import**. Section placement alone does not grant a role.
3. In **Academics**, select a department. In **Department settings**, set its institution-unique code and optional designated HOD. Clearing **Accept new workspace requests** closes that department to new staged workspace submissions. Existing records and pending reviews remain available.
4. Open **Programmes**, enter a name such as B.Tech and click **Create programme**. On its row select **Add branch**, then follow **Add batch** and **Add section**. Enter the current year and semester for the batch and choose a section advisor. Use **Student enrolment** to place students in sections. A student has one current section per department. Choose **No section** to remove an enrolment. Edit the batch to advance the semester.

   For a new intake, use **Administration → Bulk import** with the CSV template. Upload up to 2,000 new people per file. Existing memberships stay unchanged. The OIDC client needs the email scope and a verified, unique email claim. A matching Keycloak sign-in activates the membership within 30 days of import. Arrange sign-in access separately through your identity provider.

   For attendance, the HOD allocates a subject in **Subjects**. Select it in **Timetable → Schedule class**. When the class starts the assigned instructor opens **Take attendance**. Submitted counts appear on the student's **Overview**. See the [role walkthroughs](docs/ROLE_TESTING.md).
5. In **Workflow designer**, publish the review sequences you need. Choose department-scoped Faculty and HOD stages to use academic assignments. In **Resources**, create the campus room or lab. Return to **Academics → Booking policies**, select the unassigned resource, confirm its department and choose a default workflow. Optionally override it for faculty, HOD and campus admin requests. Provide a separate reviewer for each route to prevent self-review. Only blank campus policies can be attached to a department here. Graph-based policies stay in Reservation policies.
6. Verify the route from **New request** and the reviewer's **Approval inbox**. New review tasks use the designated HOD or the student's section advisor for the resource department. When no designation exists, the existing eligible reviewer selection applies. If an assigned reviewer loses their grant, replace or clear that assignment before retrying. Previously queued tasks keep their assignee.

Campus admins can maintain academic units and enrolments in their delegated campuses. Institution admins also control departmental settings and booking policies. Changes are audited. Use a disposable local Compose stack with demo identities for the automated test. It creates and removes a temporary institution.

```powershell
$env:CAMPUSOS_TEST_ACADEMICS = '1'
$env:CAMPUSOS_BROWSER_CHANNEL = 'msedge'
npm --prefix frontend run test:smoke -- academics.spec.ts
```

### Try the CSE lab approval

Run the three startup commands above after updating an existing checkout. The initializer adds any missing demo secrets to the ignored `.env` file. Compose recreates the disposable Keycloak service when its environment changes. The fixture job adds the Alder North departments CSE, ECE and Facilities, the Technical Club and the following fictional users.

| Login | Role | Scope |
|---|---|---|
| `student-01`, `student-02` | Students | CSE |
| `faculty-01` | Request rooms and labs, review student bookings | CSE |
| `hod-cse` | Review student and faculty bookings, request facilities | CSE |
| `resource-manager` | Resource manager | CSE |
| `club-organizer` | Club organizer | Technical Club |
| `dispatcher-01`, `technician-01` | Dispatcher and technician | Alder North |
| `auditor-01`, `campus-admin` | Auditor and campus administrator | Alder North |

Find each password in `.env` using the uppercase login with hyphens replaced by underscores, for example `CAMPUSOS_DEMO_STUDENT_01_PASSWORD`. For the campus administrator's second factor run `./infrastructure/admin-code.ps1 -User campus-admin`. The default command still serves `local-admin`.

1. Use separate browser profiles for the three users, or sign out between steps. Choose **Alder Institute** in each session.
2. As `student-01`, open **New request**, select **Robotics Lab** or **Computer Lab** and choose an unused future interval. The resource selects **CSE lab booking** automatically.
3. As `faculty-01`, open **Approval inbox** and approve the request. The student should still see **In review**.
4. As `hod-cse`, approve the second review. Refresh **My requests** as the student to check the result and both reviewers in the timeline. The final decision can return a conflict if the slot was taken.

**Faculty test or practical.** Sign in as `faculty-01`, open **New request**, select **CSE Exam Room 101**, **Computer Lab** or **Robotics Lab**, and enter the exam, section, time and purpose. **CSE faculty booking** goes straight to `hod-cse`. Check the requester, resource, local time and purpose in **Approval inbox** before approving, returning for changes or rejecting.

| Alder North booking | Review order |
|---|---|
| CSE classroom or lab, ordinary member including a student | CSE faculty → CSE HOD |
| Same resources, matching faculty grant | CSE HOD |
| Same resources, matching HOD grant | Campus administrator |
| Shared studio, auditorium, media kit or sports court, including club events | Campus administrator |
| Electronics Lab, pending ECE reviewer staffing | Campus administrator |
| Campus administrator using any of these resources | Institution administrator (`local-admin`) |

These are demo policies. The API checks grants at submission, and a requester cannot review their own request. A CSE resource manager can maintain the CSE inventory without gaining academic approval rights. Dispatchers triage maintenance reports and assign technicians. Auditors can inspect campus audit activity. These staff roles retain ordinary member booking access. Existing requests keep their original workflow version.

For automated verification after frontend setup, run the following from the repository root. The tests use demo accounts, cancel confirmed test bookings and reject sample workshop requests. The request history and notifications remain visible.

```powershell
$env:CAMPUSOS_BROWSER_CHANNEL = 'msedge'
$env:CAMPUSOS_TEST_DEPARTMENT = '1'
npm --prefix frontend run test:smoke -- department.spec.ts --workers=1
```

## Build and verify

The backend Docker build uses the Apache Maven Wrapper, verifies the Maven distribution checksum, compiles with Java 25, runs tests and packages the Spring Boot jar. A local Java installation is optional. With JDK 25 and JAVA_HOME configured, use `backend/mvnw.cmd -f backend/pom.xml verify` from the root on Windows, or `sh backend/mvnw -f backend/pom.xml verify` with unzip available on Unix.

For an existing Phase 2 checkout, rerun `./infrastructure/init-local.ps1` before Compose startup. It adds missing settings while preserving existing credentials. Compose runs the `provision` job to create the dedicated migration login and install btree_gist. The `migrate` job applies and validates the versioned Flyway migrations in the campusos schema. The API starts after both jobs exit successfully. To revalidate the running database, use `docker compose run --rm --no-deps migrate`. Keep published migration files unchanged and add new versions for later changes.

The verification profile rehearses migration from an empty schema, upgrades a populated V2 schema, validates checksums, and replays the latest version. It exercises tenant policies and concurrent booking constraints with the runtime login, then removes its temporary schemas. It saves before-and-after unread-notification plans and a seeded resource-search plan under `.local/evidence/`. [Database verification and query plans](docs/DATABASE_VERIFICATION.md)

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

## Sign in and switch institutions

Open [CampusOS](http://127.0.0.1:18080) using the exact loopback address registered with Keycloak. Select **Sign in with Keycloak**. The fictional username is `local-probe`. Its password is the value of `CAMPUSOS_SMOKE_PASSWORD` in your ignored root `.env`. Choose Alder Institute or Birch College to view its campuses. Cedar Academy provides a foreign institution for negative tests. The fixture command is opt-in and preserves subsequent revocations.

Spring Security exchanges the authorization code using a confidential client and PKCE. A rotated, HttpOnly, Secure, SameSite=Lax cookie scoped to /api identifies a server-side Tomcat session with a 30-minute idle timeout. This single-instance configuration requires sign-in again after API restart. Use HTTPS for a non-loopback installation. Sign out invalidates the application session and takes the browser to Keycloak to end SSO.

The server resolves the signed issuer and subject with a narrowly scoped database function. Each workspace read verifies active, unexpired membership and an enabled account and institution, binds the tenant inside the same transaction and queries through RLS. Session changes require a CSRF token and the previous selection. A stale tab receives 409 and must refresh. The privileged Keycloak fixture requires authenticator enrollment. Account recovery sends email to the [local test mailbox](http://127.0.0.1:18082). Use only fictional credentials with this development realm and mailbox.

For all browser checks, run in `frontend/` with the stack and fixtures ready:

```powershell
$env:CAMPUSOS_BROWSER_CHANNEL = 'msedge'
$env:CAMPUSOS_TEST_IDENTITY = '1'
$env:CAMPUSOS_TEST_REVOCATION = '1'
$env:CAMPUSOS_TEST_ADMIN = '1'
$env:CAMPUSOS_TEST_WORKSPACE = '1'
npm run test:smoke
```

The revocation test uses local Docker access to create and clean up a temporary institution. The recovery test resets the password of its dedicated fictional account.

## Try the campus workspace

1. Sign in as `local-probe` and choose **Alder Institute**. Browse the resource catalog, open the calendar, or create a request using the published **Campus request** workflow.
2. In a separate browser profile, sign in as `local-admin`, choose Alder, and open **Approval inbox**. The request enters review immediately. A resource slot becomes confirmed only after final approval successfully allocates it in PostgreSQL.
3. Open **More** to find **Maintenance** and **Workflow designer**. An administrator can triage reports, assign technicians, and publish ordered review stages. Requests retain the version they started with.

The workspace test provisions an isolated institution and checks publication, approvals, competing requests, calendar status, maintenance reporting, notifications, and responsive navigation. The local fixture accounts and sample records are fictional.

### Review the administration screens

Sign in as `local-admin` with the generated `CAMPUSOS_ADMIN_PASSWORD` from the local `.env`. Run `./infrastructure/admin-code.ps1` at the repository root for the development account's one-time code. Select Alder and open **More → Administration** to manage campuses, departments, clubs, laboratories, memberships and scoped grants. Select Birch to review the same user's limited authority over Birch Central.

Add a membership using the user's exact Keycloak subject. The invited status records a pending membership. A home campus determines which campus administrators can see the member. Institution administrators manage membership status and expiry. Campus administrators can assign operational roles within their delegated campus and time limit. Institution administrators can also assign campus administrator, head of department and auditor roles. Platform and institution administrator appointments are provisioned separately.

### Review a workflow

Select an institution, open **My requests**, and choose **Graph workflows**. Expand **Workflow editor** as an authorized administrator. Create a draft, edit the graph JSON and publish a version. START, REVIEW and ACTION each have one successor. A CONDITION compares the submitted purpose with a string using EQ or NEQ and has MATCH and ELSE edges. END closes the path. For an institution-wide draft the initial review uses a faculty grant at institution scope.

Use **Submit a request** to start the current publication. The assigned reviewer acts from **Review inbox**. **My requests** shows the publication number, decisions and clarification history. Open that request to resubmit a returned revision.

With the local Compose stack and fictional memberships running, run the two-user browser test from the repository root.

```powershell
$env:CAMPUSOS_BROWSER_CHANNEL = 'msedge'
$env:CAMPUSOS_TEST_WORKFLOW = '1'
npm --prefix frontend run test:smoke -- workflow.spec.ts
```

### Review a reservation

Open **More → Resources**, then choose **Reservation policies** to add a campus resource and select a published graph workflow. A scoped manager can revise its daily opening hours, maximum duration, minimum notice and advance booking horizon. Select a resource to view its availability or submit a booking. Enter times with an explicit offset, for example `2027-01-12T10:00+05:30`. Calendar intervals use the displayed campus time zone.

Complete the reviews in **Review inbox**. Use **Reservations** to check the result or cancel an eligible booking. A manager can record an outage, see affected bookings, check equipment out during its slot, record damage and check it back in. The availability calendar masks requester and booking details.

With the local Compose stack and demo fixtures running, these commands exercise the 100-request HTTP race and the PostgreSQL rollback and constraint tests.

```powershell
$env:CAMPUSOS_BROWSER_CHANNEL = 'msedge'
$env:CAMPUSOS_TEST_BOOKING = '1'
npm --prefix frontend run test:smoke -- reservation.spec.ts
docker compose --profile verify run --build --rm verify
```

## Troubleshooting

- **No Docker connection.** Start Docker Desktop and select the Linux engine. Check `docker version` for both client and server.
- **The page reports a connection error.** Inspect `docker compose ps` and `docker compose logs --tail=60 api db`. Check the API directly at `http://127.0.0.1:18081/api/v1/environment`. Restore the original local credentials if the database volume predates a regenerated environment file.
- **A published port is busy.** The supplied tests and OIDC redirect use ports 18080 and 18081. Free those ports or update the bindings, Vite proxy, smoke-test origin and realm callback together.
- **Dependency downloads fail.** Check access to Maven Central, npm and the container registries. The Docker build caches Maven dependencies, and the verify profile retains a separate Maven cache volume.
