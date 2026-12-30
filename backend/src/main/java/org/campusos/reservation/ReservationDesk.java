package org.campusos.reservation;

import java.time.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.campusos.audit.AdminAudit;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Service
public class ReservationDesk {
    public record Rules(UUID workflowId, int opensAtHour, int closesAtHour, int maxMinutes, int noticeMinutes, int horizonDays) {}
    public record ResourceEdit(UUID campusId, UUID departmentId, UUID laboratoryId, String name, String type, int capacity, Rules rules) {}
    public record Resource(UUID id, UUID campusId, String campus, String zone, String name, String type, int capacity,
                           long version, Long revision, String policy, boolean manageable) {}
    public record Slot(UUID resourceId, OffsetDateTime start, OffsetDateTime end) {}
    public record Busy(String kind, OffsetDateTime start, OffsetDateTime end) {}
    public record Booking(UUID id, UUID requestId, UUID resourceId, String name, String state, long version,
                          OffsetDateTime start, OffsetDateTime end, boolean owned, boolean manageable, boolean affected) {}
    public record Closure(OffsetDateTime start, OffsetDateTime end, String reason) {}
    private final JdbcClient db;
    private final ObjectMapper mapper;
    private final AdminAudit audit;

    public ReservationDesk(JdbcClient db, ObjectMapper mapper, AdminAudit audit) {
        this.db=db;
        this.mapper=mapper;
        this.audit=audit;
    }

    // Match each live role grant against the actual resource hierarchy.
    private static final String MANAGES = """
            exists(select from role_grants g where g.tenant_id=r.tenant_id and g.membership_id=:actor
              and g.revoked_at is null and g.valid_from<=now() and (g.valid_until is null or g.valid_until>now())
              and ((:privileged and g.role_code='INSTITUTION_ADMIN' and num_nonnulls(g.campus_id,g.department_id,g.laboratory_id,g.club_id)=0)
                or (:privileged and g.role_code='CAMPUS_ADMIN' and g.campus_id=r.campus_id)
                or (g.role_code='RESOURCE_MANAGER' and
                      (g.campus_id=r.campus_id or g.department_id=r.department_id or g.laboratory_id=r.laboratory_id))))
            """;

    public List<Resource> catalog(UUID tenant, UUID actor, boolean privileged, String query) {
        return db.sql("""
                select r.id,r.campus_id,c.name as campus,c.iana_zone as zone,r.name,r.type,r.capacity,r.version,
                    p.revision,p.rules::text as policy,
                """ + MANAGES + """
                 as manageable from resources r join campuses c on (c.tenant_id,c.id)=(r.tenant_id,r.campus_id)
                 left join lateral(select revision,rules from resource_policies where tenant_id=r.tenant_id and resource_id=r.id
                     and effective_at<=now() order by revision desc limit 1) p on true
                 where r.tenant_id=:tenant and r.status='ACTIVE' and
                    (r.name ilike :q or r.type ilike :q or c.name ilike :q) order by c.name,r.name,r.id
                """).param("actor",actor).param("privileged",privileged).param("tenant",tenant)
                .param("q","%"+(query==null?"":query.strip())+"%").query(Resource.class).list();
    }

    public void requireManager(UUID tenant,UUID actor,boolean privileged,UUID resource) {
        boolean allowed=db.sql("select "+MANAGES+" from resources r where r.tenant_id=:tenant and r.id=:id for update")
                .param("tenant",tenant).param("actor",actor).param("privileged",privileged).param("id",resource)
                .query(Boolean.class).optional().orElseThrow(ReservationDesk::missing);
        if (!allowed) throw denied();
    }

    public UUID create(UUID tenant,UUID actor,ResourceEdit edit) {
        if (edit.name()==null || edit.name().isBlank() || edit.type()==null || edit.type().isBlank() || edit.capacity()<1)
            throw invalid("Supply a name, type and positive capacity");
        UUID id=db.sql("""
                insert into resources(tenant_id,campus_id,department_id,laboratory_id,name,type,capacity,status)
                values (?,?,?,?,?,?,?,'ACTIVE') returning id
                """).params(tenant,edit.campusId(),edit.departmentId(),edit.laboratoryId(),edit.name().strip(),edit.type().strip(),edit.capacity())
                .query(UUID.class).single();
        policy(tenant,actor,id,0,edit.rules());
        return id;
    }

    public void policy(UUID tenant,UUID actor,UUID resource,long expected,Rules rules) {
        if (rules==null || rules.workflowId()==null || rules.opensAtHour()<0 || rules.closesAtHour()>24
                || rules.opensAtHour()>=rules.closesAtHour() || rules.maxMinutes()<1 || rules.maxMinutes()>1440
                || rules.noticeMinutes()<0 || rules.horizonDays()<1 || rules.horizonDays()>730)
            throw invalid("Check the workflow, opening hours and booking limits");
        boolean published=db.sql("""
                select exists(select from workflow_definitions d join workflow_versions v on (v.tenant_id,v.definition_id)=(d.tenant_id,d.id)
                join resources r on r.tenant_id=d.tenant_id and r.id=? where d.tenant_id=? and d.id=?
                and jsonb_exists(v.graph,'nodes') and (d.department_id is null or d.department_id=r.department_id))
                """).params(resource,tenant,rules.workflowId()).query(Boolean.class).single();
        if (!published) throw invalid("Choose a published workflow in the resource scope");
        if(db.sql("update resources set version=version+1 where tenant_id=? and id=? and version=?")
                .params(tenant,resource,expected).update()!=1) throw stale();
        db.sql("""
                insert into resource_policies(tenant_id,resource_id,revision,rules,effective_at)
                select ?,?,coalesce(max(revision),0)+1,?::jsonb,now() from resource_policies where tenant_id=? and resource_id=?
                """).params(tenant,resource,mapper.writeValueAsString(rules),tenant,resource).update();
        audit.record(tenant,actor,"RESOURCE_POLICY_PUBLISHED","RESOURCE",resource,rules);
    }

    public List<Busy> calendar(UUID tenant,UUID resource,OffsetDateTime from,OffsetDateTime until) {
        interval(from,until);
        if(Duration.between(from,until).compareTo(Duration.ofDays(93))>0) throw invalid("Choose at most 93 days");
        return db.sql("""
                select kind,greatest(lower(slot),:start) as start,least(upper(slot),:end) as end from
                  (select 'BOOKED' as kind,slot from allocations where tenant_id=:tenant and resource_id=:resource and active
                   union all select case when exists(select from teaching_sessions t
                       where t.tenant_id=c.tenant_id and t.closure_id=c.id) then 'BOOKED' else 'OUTAGE' end,slot
                   from resource_closures c where c.tenant_id=:tenant and c.resource_id=:resource and c.restored_at is null) entries
                where slot && tstzrange(:start,:end,'[)') order by start,kind
                """).param("start",from).param("end",until).param("tenant",tenant).param("resource",resource).query(Busy.class).list();
    }

    public void request(UUID tenant, UUID request, UUID definition, Slot slot) {
        interval(slot.start(),slot.end());
        record Policy(UUID id,String rules,String zone) {}
        db.sql("select id from resources where tenant_id=? and id=? for update").params(tenant,slot.resourceId())
                .query(UUID.class).optional().orElseThrow(ReservationDesk::missing);
        var policy=db.sql("""
                select p.id,p.rules::text,c.iana_zone as zone from resources r
                join campuses c on (c.tenant_id,c.id)=(r.tenant_id,r.campus_id)
                join resource_policies p on (p.tenant_id,p.resource_id)=(r.tenant_id,r.id)
                where r.tenant_id=? and r.id=? and r.status='ACTIVE' and p.effective_at<=clock_timestamp()
                order by p.revision desc limit 1
                """).params(tenant,slot.resourceId()).query(Policy.class).optional().orElseThrow(ReservationDesk::missing);
        var rules=mapper.readValue(policy.rules(),Rules.class);
        if(!definition.equals(rules.workflowId())) throw invalid("Use the resource's approval workflow");
        var now=Instant.now();
        var zone=ZoneId.of(policy.zone());
        var day=slot.start().atZoneSameInstant(zone).toLocalDate();
        var opens=day.atStartOfDay().plusHours(rules.opensAtHour()).atZone(zone).toInstant();
        var closes=day.atStartOfDay().plusHours(rules.closesAtHour()).atZone(zone).toInstant();
        if(slot.start().toInstant().isBefore(now.plus(Duration.ofMinutes(rules.noticeMinutes())))
                || slot.end().toInstant().isAfter(now.plus(Duration.ofDays(rules.horizonDays())))
                || slot.start().toInstant().isBefore(opens) || slot.end().toInstant().isAfter(closes)
                || Duration.between(slot.start(),slot.end()).compareTo(Duration.ofMinutes(rules.maxMinutes()))>0)
            throw invalid("This interval is outside the resource's booking policy");
        db.sql("""
                insert into reservations(tenant_id,request_id,resource_id,policy_id,requested_slot,state)
                values (?,?,?,?,tstzrange(?,?,'[)'),'IN_REVIEW')
                """).params(tenant,request,slot.resourceId(),policy.id(),slot.start(),slot.end()).update();
    }

    public String finish(UUID tenant,UUID request,UUID actor) {
        var booking=db.sql("select id from reservations where tenant_id=? and request_id=?")
                .params(tenant,request).query(UUID.class).optional();
        if(booking.isEmpty()) return "COMPLETED";
        UUID id=booking.get();
        boolean won=db.sql("select allocate_reservation(?,?)").params(tenant,id).query(Boolean.class).single();
        String state=won?"CONFIRMED":"CONFLICT";
        db.sql("update reservations set state=?,version=version+1 where tenant_id=? and id=?").params(state,tenant,id).update();
        event(tenant,actor,id,"RESERVATION_"+state,Map.of("requestId",request));
        return won?"CONFIRMED":"ALLOCATION_CONFLICT";
    }

    public void reject(UUID tenant,UUID request) {
        db.sql("update reservations set state='REJECTED',version=version+1 where tenant_id=? and request_id=? and state='IN_REVIEW'")
                .params(tenant,request).update();
    }

    public List<Booking> bookings(UUID tenant,UUID actor,boolean privileged) {
        return db.sql("""
                select b.id,b.request_id,b.resource_id,r.name,b.state,b.version,lower(b.requested_slot) as start,
                upper(b.requested_slot) as end,q.requester_id=:actor as owned,
                exists(select from resource_closures c where c.tenant_id=b.tenant_id and c.resource_id=b.resource_id
                    and c.restored_at is null and c.slot && b.requested_slot and upper(b.requested_slot)>now()
                    and b.state in ('CONFIRMED','CHECKED_OUT')) as affected,
                """+MANAGES+" as manageable "+"""
                from reservations b join requests q on (q.tenant_id,q.id)=(b.tenant_id,b.request_id)
                join resources r on (r.tenant_id,r.id)=(b.tenant_id,b.resource_id)
                where b.tenant_id=:tenant and (q.requester_id=:actor or
                """+MANAGES+") order by lower(b.requested_slot),b.id").param("tenant",tenant).param("actor",actor)
                .param("privileged",privileged).query(Booking.class).list();
    }

    public void transition(UUID tenant,UUID actor,boolean privileged,UUID id,long expected,String action) {
        record Target(UUID requestId,UUID resourceId,UUID requesterId,String state,long version,boolean inSlot) {}
        // Workflow decisions lock the instance first. Follow the same order on cancellation.
        db.sql("""
                select i.id from workflow_instances i join reservations b on (i.tenant_id,i.request_id)=(b.tenant_id,b.request_id)
                where b.tenant_id=? and b.id=? for update of i
                """).params(tenant,id).query(UUID.class).optional().orElseThrow(ReservationDesk::missing);
        var target=db.sql("""
                select b.request_id,b.resource_id,q.requester_id,b.state,b.version,b.requested_slot @> clock_timestamp() as in_slot
                from reservations b join requests q on (q.tenant_id,q.id)=(b.tenant_id,b.request_id)
                where b.tenant_id=? and b.id=? for update of b
                """).params(tenant,id).query(Target.class).single();
        if(!"CANCEL".equals(action) || !actor.equals(target.requesterId())) requireManager(tenant,actor,privileged,target.resourceId());
        if(target.version()!=expected) throw stale();
        String next;
        switch(action) {
            case "CANCEL" -> {
                if(!List.of("CONFIRMED","IN_REVIEW").contains(target.state())) throw stale();
                next="CANCELLED";
                db.sql("update workflow_instances set state='CANCELLED',version=version+1 where tenant_id=? and request_id=?")
                        .params(tenant,target.requestId()).update();
                db.sql("update approval_tasks set state='CANCELLED',version=version+1 where tenant_id=? and state='PENDING' and execution_id in (select id from node_executions where tenant_id=? and request_id=?)")
                        .params(tenant,tenant,target.requestId()).update();
                db.sql("update node_executions set state='CANCELLED' where tenant_id=? and request_id=? and state='WAITING'").params(tenant,target.requestId()).update();
            }
            case "CHECK_OUT" -> {
                if(!"CONFIRMED".equals(target.state()) || !target.inSlot()) throw stale();
                if(db.sql("select exists(select from resource_closures where tenant_id=? and resource_id=? and restored_at is null and slot @> clock_timestamp())")
                        .params(tenant,target.resourceId()).query(Boolean.class).single()) throw stale();
                next="CHECKED_OUT";
            }
            case "DAMAGE","CHECK_IN" -> {
                if(!"CHECKED_OUT".equals(target.state())) throw stale();
                next=action.equals("DAMAGE")?"CHECKED_OUT":"COMPLETED";
            }
            default -> throw invalid("Unknown reservation action");
        }
        if(!action.equals("CANCEL")) db.sql("insert into custody_events(tenant_id,reservation_id,actor_id,action) values (?,?,?,?)")
                .params(tenant,id,actor,action).update();
        if(next.equals("CANCELLED") || next.equals("COMPLETED")) {
            db.sql("update allocations set active=false where tenant_id=? and reservation_id=? and active").params(tenant,id).update();
            db.sql("update requests set state=?,version=version+1 where tenant_id=? and id=?").params(next,tenant,target.requestId()).update();
        }
        db.sql("update reservations set state=?,version=version+1 where tenant_id=? and id=?").params(next,tenant,id).update();
        event(tenant,actor,id,"RESERVATION_"+action,Map.of("state",next));
    }

    public UUID close(UUID tenant,UUID actor,UUID resource,Closure closure) {
        interval(closure.start(),closure.end());
        return openOutage(tenant,actor,resource,null,closure.start(),closure.end(),closure.reason());
    }

    public UUID openOutage(UUID tenant,UUID actor,UUID resource,UUID ticketId,OffsetDateTime start,OffsetDateTime end,String reason) {
        if(reason==null || reason.isBlank()) throw invalid("Supply an outage reason");
        db.sql("select id from resources where tenant_id=? and id=? for update").params(tenant,resource)
                .query(UUID.class).optional().orElseThrow(ReservationDesk::missing);
        OffsetDateTime effectiveStart = start;
        if(effectiveStart!=null && effectiveStart.getNano()%1000!=0) throw invalid("Supply start instant with valid precision");
        if(end!=null) interval(effectiveStart,end);
        UUID id = (effectiveStart==null
                ? db.sql("insert into resource_closures(tenant_id,resource_id,ticket_id,slot,reason) values (?,?,?,tstzrange(clock_timestamp(),null::timestamptz,'[)'),?) returning id")
                    .params(tenant,resource,ticketId,reason.strip())
                : db.sql("insert into resource_closures(tenant_id,resource_id,ticket_id,slot,reason) values (?,?,?,tstzrange(?::timestamptz,?::timestamptz,'[)'),?) returning id")
                    .params(tenant,resource,ticketId,effectiveStart,end,reason.strip()))
                .query(UUID.class).single();
        var impacted=db.sql("""
                select a.reservation_id from allocations a join resource_closures c on (c.tenant_id,c.resource_id)=(a.tenant_id,a.resource_id)
                where c.tenant_id=? and c.id=? and a.active and a.slot && c.slot
                """).params(tenant,id).query(UUID.class).list();
        for(UUID booking:impacted) event(tenant,actor,booking,"RESERVATION_OUTAGE_IMPACT",Map.of("closureId",id));
        event(tenant,actor,resource,"RESOURCE_OUTAGE",Map.of("closureId",id,"affected",impacted.size()));
        return id;
    }

    public int restoreTicketOutages(UUID tenant,UUID actor,UUID ticketId) {
        record OpenClosure(UUID id,UUID resourceId) {}
        var closures=db.sql("""
                select id,resource_id from resource_closures
                where tenant_id=? and ticket_id=? and restored_at is null order by id for update
                """).params(tenant,ticketId).query(OpenClosure.class).list();
        if(closures.isEmpty()) return 0;
        for(var closure:closures) {
            db.sql("select id from resources where tenant_id=? and id=? for update").params(tenant,closure.resourceId()).query(UUID.class).single();
            db.sql("""
                    update resource_closures
                    set slot = case when lower(slot) < clock_timestamp()
                                    then tstzrange(lower(slot), clock_timestamp(), '[)')
                                    else slot end,
                        restored_at = clock_timestamp()
                    where tenant_id=? and id=?
                    """).params(tenant,closure.id()).update();
            event(tenant,actor,closure.resourceId(),"RESOURCE_RESTORED",Map.of("closureId",closure.id(),"ticketId",ticketId));
        }
        return closures.size();
    }

    public boolean hasActiveTicketOutage(UUID tenant,UUID ticketId) {
        return db.sql("""
                select exists(select from resource_closures where tenant_id=? and ticket_id=?
                  and restored_at is null and (upper_inf(slot) or upper(slot) > clock_timestamp()))
                """).params(tenant,ticketId).query(Boolean.class).single();
    }

    private void event(UUID tenant,UUID actor,UUID id,String type,Object payload) {
        audit.record(tenant,actor,type,"RESOURCE_OUTAGE".equals(type)?"RESOURCE":"RESERVATION",id,payload);
        db.sql("""
                insert into outbox_events(tenant_id,event_type,aggregate_id,schema_version,payload,state,trace_id)
                values (?,?,?,1,?::jsonb,'PENDING',?)
                """).params(tenant,type,id,mapper.writeValueAsString(payload),UUID.randomUUID().toString()).update();
    }

    private static void interval(OffsetDateTime start,OffsetDateTime end) {
        if(start==null || end==null || start.getNano()%1000!=0 || end.getNano()%1000!=0 || !end.isAfter(start)) throw invalid("Supply start and end instants with offsets");
    }
    private static ResponseStatusException invalid(String message){return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,message);}
    private static ResponseStatusException stale(){return new ResponseStatusException(HttpStatus.CONFLICT,"Reservation changed or unavailable");}
    private static ResponseStatusException missing(){return new ResponseStatusException(HttpStatus.NOT_FOUND);}
    private static ResponseStatusException denied(){return new ResponseStatusException(HttpStatus.FORBIDDEN);}
}
