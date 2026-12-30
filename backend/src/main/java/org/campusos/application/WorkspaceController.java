package org.campusos.application;

import static org.campusos.application.WorkspaceAccess.*;

import jakarta.servlet.http.HttpSession;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.campusos.identity.InstitutionAccess;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.WebUtils;

@RestController
@RequestMapping("/api/v1/operations")
class WorkspaceController {
    private final TransactionTemplate transactions;
    private final InstitutionAccess identity;
    private final JdbcClient db;
    private final WorkspaceCatalog catalog;
    private final WorkspaceMaintenance maintenance;
    private final WorkspaceWorkflow workflow;
    private final WorkspaceActivity activity;
    private final Timetable timetable;
    private final SubjectDesk subjects;
    private final PersonalProfiles personal;
    private final Attendance attendance;

    WorkspaceController(TransactionTemplate transactions, InstitutionAccess identity, JdbcClient db, WorkspaceCatalog catalog,
                        WorkspaceMaintenance maintenance, WorkspaceWorkflow workflow, WorkspaceActivity activity, Timetable timetable,
                        SubjectDesk subjects, PersonalProfiles personal,Attendance attendance) {
        this.attendance=attendance;
        this.personal=personal;
        this.subjects=subjects;
        this.timetable = timetable;
        this.transactions = transactions;
        this.identity = identity;
        this.db = db;
        this.catalog = catalog;
        this.maintenance = maintenance;
        this.workflow = workflow;
        this.activity = activity;
    }

    private <T> T scoped(OidcUser user, HttpSession session, UUID tenant, Function<WorkspaceAccess, T> operation) {
        synchronized (WebUtils.getSessionMutex(session)) {
            if (!tenant.equals(session.getAttribute("activeInstitution"))) throw conflict("Institution selection changed. Refresh your workspace.");
            return transactions.execute(tx -> {
                var claims = user.getIdToken().getClaimAsStringList("campusos_identity_roles");
                boolean privileged = claims != null && claims.contains("campusos-privileged");
                UUID member = identity.bind(user.getIssuer().toString(), user.getSubject(), tenant);
                return operation.apply(WorkspaceAccess.resolve(db, tenant, member, privileged));
            });
        }
    }

    record Totals(long resources, long requests, long approvals, long maintenance, long unread) {}
    record Overview(Totals totals, List<WorkspaceWorkflow.RequestItem> requests, List<WorkspaceWorkflow.Task> approvals,
                    List<WorkspaceMaintenance.Ticket> tickets, List<WorkspaceActivity.Notice> notifications, List<Day> activity) {}
    record Day(java.time.LocalDate day, long count) {}
    record Metric(String key, long count) {}
    record Analytics(List<Day> activity, List<Metric> requests, List<Metric> maintenance, List<Metric> resources) {}
    record SearchHit(UUID id, String kind, String title, String context) {}

    @GetMapping("/profile")
    WorkspaceActivity.Profile profile(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant) {
        return scoped(user,session,tenant,activity::profile);
    }

    @GetMapping("/profile/details")
    PersonalProfiles.CollegeProfile ownDetails(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant) {
        return scoped(user,session,tenant,personal::read);
    }

    @PutMapping("/profile/details")
    PersonalProfiles.CollegeProfile saveOwnDetails(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@RequestBody PersonalProfiles.PersonalDetails edit) {
        return scoped(user,session,tenant,a->personal.save(a,edit));
    }

    @PutMapping("/profile")
    WorkspaceActivity.Profile settings(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                                       @RequestBody WorkspaceActivity.Preferences preferences) {
        return scoped(user,session,tenant,a -> activity.settings(a,preferences));
    }

    @GetMapping("/overview")
    Overview overview(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant) {
        return scoped(user,session,tenant,a -> {
            var requests = workflow.requests(a,"");
            var approvals = workflow.tasks(a);
            var tickets = maintenance.tickets(a,"");
            var notices = activity.inbox(a);
            long resourceCount = db.sql("select count(*) from resources where tenant_id=? and status='ACTIVE'")
                    .param(a.tenant()).query(Long.class).single();
            long ownCount = db.sql("select count(*) from requests where tenant_id=? and requester_id=?")
                    .params(a.tenant(),a.member()).query(Long.class).single();
            long taskCount = db.sql("select count(*) from approval_tasks where tenant_id=? and assignee_id=? and state='PENDING'")
                    .params(a.tenant(),a.member()).query(Long.class).single();
            return new Overview(new Totals(resourceCount,ownCount,taskCount,tickets.stream()
                    .filter(t -> !List.of("CLOSED","CANCELLED").contains(t.state())).count(),notices.unread()),
                    requests.stream().limit(5).toList(), approvals.stream().limit(4).toList(),
                    tickets.stream().filter(t -> !List.of("CLOSED","CANCELLED").contains(t.state())).limit(4).toList(),
                    notices.items().stream().limit(4).toList(), trend(a,7,true));
        });
    }

    @GetMapping("/search")
    List<SearchHit> search(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                           @RequestParam String q) {
        if (q.length() > 120) throw invalid("Search can contain up to 120 characters.");
        if (q.strip().length() < 2) return List.of();
        return scoped(user,session,tenant,a -> {
            String term = q.strip();
            var hits = new ArrayList<SearchHit>();
            catalog.list(a,term).stream().limit(6).forEach(r -> hits.add(new SearchHit(r.id(),"resources",r.name(),r.campusName())));
            workflow.requests(a,term).stream().limit(6).forEach(r -> hits.add(new SearchHit(r.id(),"requests",r.title(),r.state())));
            workflow.tasks(a).stream().filter(t -> t.title().toLowerCase(java.util.Locale.ROOT).contains(term.toLowerCase(java.util.Locale.ROOT)))
                    .limit(4).forEach(t -> hits.add(new SearchHit(t.id(),"approvals",t.title(),t.stage())));
            maintenance.tickets(a,term).stream().limit(6).forEach(t -> hits.add(new SearchHit(t.id(),"maintenance",t.category(),t.campusName())));
            if (a.institutionAdmin()) workflow.definitions(a).stream()
                    .filter(d -> d.name().toLowerCase(java.util.Locale.ROOT).contains(term.toLowerCase(java.util.Locale.ROOT)))
                    .limit(4).forEach(d -> hits.add(new SearchHit(d.id(),"workflows",d.name(),"Workflow")));
            return hits;
        });
    }

    @GetMapping("/analytics")
    Analytics analytics(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                        @RequestParam(defaultValue="30") int days) {
        if (!List.of(7,30,90).contains(days)) throw invalid("Choose a 7, 30 or 90 day period.");
        return scoped(user,session,tenant,a -> {
            if (!a.fullAudit() && a.auditCampuses().isEmpty()) throw forbidden();
            var requests = db.sql("""
                    select r.state as key,count(*) from requests r
                    """ + REQUEST_SCOPE + """
                    where r.tenant_id=:tenant and first_revision.submitted_at>=current_date-(:days-1)
                    """ + (a.fullAudit() ? "" : " and coalesce(s.campus_id,d.campus_id) in (:campuses)")
                    + " group by r.state order by count desc,r.state").param("tenant",a.tenant()).param("days",days);
            if (!a.fullAudit()) requests = requests.param("campuses",a.auditCampuses());
            return new Analytics(trend(a,days,false),requests.query(Metric.class).list(),
                    campusMetrics(a,"maintenance_tickets","state::text"),campusMetrics(a,"resources","status"));
        });
    }

    private List<Metric> campusMetrics(WorkspaceAccess a, String table, String key) {
        var statement = db.sql("select " + key + " as key,count(*) from " + table + " where tenant_id=:tenant"
                + (a.fullAudit() ? "" : " and campus_id in (:campuses)") + " group by 1 order by 2 desc,1").param("tenant",a.tenant());
        if (!a.fullAudit()) statement = statement.param("campuses",a.auditCampuses());
        return statement.query(Metric.class).list();
    }

    private static final String REQUEST_SCOPE = """
            join lateral (select min(submitted_at) as submitted_at from request_revisions p
                where (p.tenant_id,p.request_id)=(r.tenant_id,r.id)) first_revision on true
            join workflow_versions v on (v.tenant_id,v.id)=(r.tenant_id,r.workflow_version_id)
            join workflow_definitions w on (w.tenant_id,w.id)=(v.tenant_id,v.definition_id)
            left join departments d on (d.tenant_id,d.id)=(w.tenant_id,w.department_id)
            left join reservations b on (b.tenant_id,b.request_id)=(r.tenant_id,r.id)
            left join resources s on (s.tenant_id,s.id)=(b.tenant_id,b.resource_id)
            """;

    private List<Day> trend(WorkspaceAccess a,int days,boolean personal) {
        String filter = personal ? " and r.requester_id=:member" : a.fullAudit() ? "" : " and coalesce(s.campus_id,d.campus_id) in (:campuses)";
        var sql = db.sql("""
                with counts as (
                    select first_revision.submitted_at::date as day,count(*) from requests r
                """ + REQUEST_SCOPE + """
                    where r.tenant_id=:tenant and first_revision.submitted_at>=current_date-(:days-1)
                """ + filter + """
                    group by 1
                )
                select series.day::date as day,coalesce(counts.count,0) as count
                from generate_series((current_date-(:days-1))::timestamp,current_date::timestamp,interval '1 day') as series(day)
                left join counts on counts.day=series.day::date order by 1
                """).param("tenant",a.tenant()).param("days",days);
        if (personal) sql = sql.param("member",a.member());
        if (!personal && !a.fullAudit()) sql = sql.param("campuses",a.auditCampuses());
        return sql.query(Day.class).list();
    }

    @GetMapping("/notifications")
    WorkspaceActivity.Inbox notifications(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant) {
        return scoped(user,session,tenant,activity::inbox);
    }

    @PostMapping({"/notifications/read","/notifications/{id}/read"})
    WorkspaceActivity.Inbox read(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                                 @PathVariable(required=false) UUID id) {
        return scoped(user,session,tenant,a -> activity.read(a,id));
    }

    @GetMapping("/audit")
    List<WorkspaceActivity.Event> audit(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                                        @RequestParam(defaultValue="") String q) {
        return scoped(user,session,tenant,a -> activity.events(a,q.strip()));
    }

    @GetMapping("/resources")
    List<WorkspaceCatalog.Resource> resources(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                                              @RequestParam(defaultValue="") String q) {
        return scoped(user,session,tenant,a -> catalog.list(a,q.strip()));
    }

    @PostMapping({"/resources","/resources/{id}"})
    UUID saveResource(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                      @PathVariable(required=false) UUID id,@RequestBody WorkspaceCatalog.ResourceEdit input) {
        return scoped(user,session,tenant,a -> catalog.save(a,id,input));
    }

    @GetMapping("/resources/{id}")
    WorkspaceCatalog.Resource resource(@AuthenticationPrincipal OidcUser user,HttpSession session,
                                        @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id) {
        return scoped(user,session,tenant,a -> catalog.detail(a,id));
    }

    @GetMapping("/calendar")
    List<WorkspaceCatalog.CalendarEntry> calendar(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@RequestParam OffsetDateTime from,@RequestParam OffsetDateTime to,
            @RequestParam(required=false) UUID resourceId) {
        return scoped(user,session,tenant,a -> catalog.calendar(a,from,to,resourceId));
    }

    @GetMapping("/maintenance")
    List<WorkspaceMaintenance.Ticket> tickets(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                                              @RequestParam(defaultValue="") String q) {
        return scoped(user,session,tenant,a -> maintenance.tickets(a,q.strip()));
    }

    @PostMapping("/maintenance")
    UUID createTicket(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                      @RequestBody WorkspaceMaintenance.TicketEdit input) {
        return scoped(user,session,tenant,a -> maintenance.create(a,input));
    }

    @GetMapping("/maintenance/{id}")
    WorkspaceMaintenance.Ticket ticket(@AuthenticationPrincipal OidcUser user,HttpSession session,
                                         @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id) {
        return scoped(user,session,tenant,a -> maintenance.detail(a,id));
    }

    @GetMapping("/maintenance/{id}/technicians")
    List<WorkspaceMaintenance.Technician> technicians(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id) {
        return scoped(user,session,tenant,a -> maintenance.technicians(a,id));
    }

    @GetMapping("/maintenance/{id}/events")
    List<WorkspaceMaintenance.TicketEvent> ticketHistory(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id) {
        return scoped(user,session,tenant,a -> maintenance.history(a,id));
    }

    @PostMapping("/maintenance/{id}/transitions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void transition(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                    @PathVariable UUID id,@RequestBody WorkspaceMaintenance.Transition input) {
        scoped(user,session,tenant,a -> { maintenance.transition(a,id,input); return null; });
    }

    @GetMapping("/workflows")
    List<WorkspaceWorkflow.Definition> workflows(@AuthenticationPrincipal OidcUser user,HttpSession session,
                                                 @RequestHeader("X-Institution-Id") UUID tenant) {
        return scoped(user,session,tenant,workflow::definitions);
    }

    @GetMapping("/workflow-departments")
    List<Department> departments(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant) {
        return scoped(user,session,tenant,a -> {
            if (!a.institutionAdmin()) throw forbidden();
            return db.sql("""
                    select d.id,d.name,c.name as campus_name from departments d
                    join campuses c on (c.tenant_id,c.id)=(d.tenant_id,d.campus_id)
                    where d.tenant_id=? order by c.name,d.name,d.id
                    """).param(a.tenant()).query(Department.class).list();
        });
    }

    record Department(UUID id,String name,String campusName) {}

    @PostMapping({"/workflows","/workflows/{id}"})
    UUID saveWorkflow(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                      @PathVariable(required=false) UUID id,@RequestBody WorkspaceWorkflow.WorkflowEdit input) {
        return scoped(user,session,tenant,a -> workflow.save(a,id,input));
    }

    @PostMapping("/workflows/{id}/publish")
    long publish(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                 @PathVariable UUID id,@RequestBody WorkspaceWorkflow.Publish input) {
        return scoped(user,session,tenant,a -> workflow.publish(a,id,input));
    }

    @GetMapping("/subjects")
    SubjectDesk.SubjectDirectory subjects(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant) {
        return scoped(user,session,tenant,subjects::directory);
    }

    @GetMapping("/subjects/{id}/roster")
    List<String> roster(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id) {
        return scoped(user,session,tenant,a->subjects.roster(a,id));
    }

    @PostMapping("/subjects")
    UUID allocateSubject(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@RequestBody SubjectDesk.SubjectAllocation edit) {
        return scoped(user,session,tenant,a->subjects.allocate(a,edit));
    }

    @PostMapping("/subjects/{id}")
    UUID changeSubject(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id,@RequestBody SubjectDesk.SubjectChange edit) {
        return scoped(user,session,tenant,a->subjects.change(a,id,edit));
    }

    @GetMapping("/attendance")
    List<Attendance.AttendanceTotal> attendanceTotals(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant) {
        return scoped(user,session,tenant,attendance::totals);
    }

    @GetMapping("/timetable/{id}/attendance")
    Attendance.Register attendanceRegister(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id) {
        return scoped(user,session,tenant,a->attendance.read(a,id));
    }

    @PutMapping("/timetable/{id}/attendance")
    Attendance.Register recordAttendance(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id,@RequestBody Attendance.AttendanceEdit edit) {
        return scoped(user,session,tenant,a->attendance.save(a,id,edit));
    }

    @GetMapping("/timetable")
    Timetable.Week teachingWeek(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@RequestParam java.time.LocalDate start) {
        return scoped(user,session,tenant,a -> timetable.week(a,start));
    }

    @GetMapping("/timetable/options")
    Timetable.TeachingOptions teachingOptions(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@RequestParam UUID departmentId) {
        return scoped(user,session,tenant,a -> timetable.options(a,departmentId));
    }

    @PostMapping("/timetable")
    int publishLessons(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@RequestBody Timetable.SessionEdit edit) {
        return scoped(user,session,tenant,a -> timetable.publish(a,edit));
    }

    @PostMapping("/timetable/{id}/cancel")
    int cancelLessons(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id,@RequestParam(defaultValue="false") boolean remaining) {
        return scoped(user,session,tenant,a -> timetable.cancel(a,id,remaining));
    }

    @GetMapping("/booking-sections")
    List<WorkspaceWorkflow.SectionOption> bookingSections(@AuthenticationPrincipal OidcUser user, HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant, @RequestParam UUID resourceId) {
        return scoped(user,session,tenant,a -> workflow.sections(a,resourceId));
    }

    @GetMapping("/templates")
    List<WorkspaceWorkflow.Template> templates(@AuthenticationPrincipal OidcUser user,HttpSession session,
                                              @RequestHeader("X-Institution-Id") UUID tenant) {
        return scoped(user,session,tenant,workflow::templates);
    }

    @GetMapping("/requests")
    List<WorkspaceWorkflow.RequestItem> requests(@AuthenticationPrincipal OidcUser user,HttpSession session,
                                                  @RequestHeader("X-Institution-Id") UUID tenant,@RequestParam(defaultValue="") String q) {
        return scoped(user,session,tenant,a -> workflow.requests(a,q.strip()));
    }

    @PostMapping("/requests")
    @ResponseStatus(HttpStatus.CREATED)
    WorkspaceWorkflow.Outcome submit(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                                     @RequestHeader("Idempotency-Key") String key,@RequestBody WorkspaceWorkflow.Submission input) {
        return scoped(user,session,tenant,a -> workflow.submit(a,input,key));
    }

    @GetMapping("/requests/{id}")
    WorkspaceWorkflow.RequestDetail request(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                                             @PathVariable UUID id) {
        return scoped(user,session,tenant,a -> workflow.detail(a,id));
    }

    @PostMapping("/requests/{id}/cancel")
    WorkspaceWorkflow.Outcome cancel(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                                     @PathVariable UUID id) {
        return scoped(user,session,tenant,a -> workflow.cancel(a,id));
    }

    @PostMapping("/requests/{id}/resubmit")
    WorkspaceWorkflow.Outcome resubmit(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant,
                                       @PathVariable UUID id,@RequestBody WorkspaceWorkflow.Clarification input) {
        return scoped(user,session,tenant,a -> workflow.resubmit(a,id,input));
    }

    @GetMapping("/approvals")
    List<WorkspaceWorkflow.Task> inbox(@AuthenticationPrincipal OidcUser user,HttpSession session,@RequestHeader("X-Institution-Id") UUID tenant) {
        return scoped(user,session,tenant,workflow::tasks);
    }

    @PostMapping("/approvals/{id}")
    ResponseEntity<WorkspaceWorkflow.Outcome> decide(@AuthenticationPrincipal OidcUser user,HttpSession session,
            @RequestHeader("X-Institution-Id") UUID tenant,@PathVariable UUID id,@RequestBody WorkspaceWorkflow.Decision input) {
        var result = scoped(user,session,tenant,a -> workflow.decide(a,id,input));
        return ResponseEntity.status("ALLOCATION_CONFLICT".equals(result.state()) ? HttpStatus.CONFLICT : HttpStatus.OK).body(result);
    }
}
