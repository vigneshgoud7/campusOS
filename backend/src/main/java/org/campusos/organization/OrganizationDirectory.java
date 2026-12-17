package org.campusos.organization;

import java.time.ZoneId;
import java.time.DateTimeException;
import java.util.List;
import java.util.UUID;
import org.campusos.authorization.AdminAuthority;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OrganizationDirectory {
    public enum Kind {
        CAMPUS("campuses"), DEPARTMENT("departments"), CLUB("clubs"), LABORATORY("laboratories");
        final String table;
        Kind(String table) { this.table = table; }
    }
    public record Unit(UUID id, Kind kind, String name, UUID parentId, UUID campusId, String ianaZone) {}
    public record UnitEdit(Kind kind, String name, UUID parentId, String ianaZone) {}

    private final JdbcClient db;
    public OrganizationDirectory(JdbcClient db) { this.db = db; }

    public List<Unit> list(AdminAuthority actor) {
        String sql = "select id,kind,name,parent_id,campus_id,iana_zone from organization_units where tenant_id=:tenant";
        if (!actor.institutionWide()) sql += " and campus_id in (:campuses)";
        var query = db.sql(sql + " order by kind,name,id").param("tenant", actor.tenant());
        if (!actor.institutionWide()) query = query.param("campuses", actor.campuses());
        return query.query(Unit.class).list();
    }

    public Unit get(AdminAuthority actor, Kind kind, UUID id) {
        var unit = db.sql("select id,kind,name,parent_id,campus_id,iana_zone from organization_units where tenant_id=? and kind=? and id=?")
                .params(actor.tenant(),kind.name(),id).query(Unit.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        actor.requireScope(unit.campusId());
        return unit;
    }

    public UUID campusOfDepartment(UUID tenant, UUID departmentId) {
        return db.sql("select campus_id from departments where tenant_id=? and id=?")
                .params(tenant, departmentId).query(UUID.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public UUID save(AdminAuthority actor, UUID id, UnitEdit edit) {
        Kind kind = edit.kind();
        if (kind == null || edit.name() == null || edit.name().isBlank() || edit.name().length()>160)
            throw invalid("Supply a unit type and a name of up to 160 characters");
        String name = edit.name().strip();
        if (id != null) {
            var original = get(actor,kind,id);
            if (!java.util.Objects.equals(original.parentId(),edit.parentId())) throw invalid("The parent is fixed");
        }
        if (kind == Kind.CAMPUS) {
            if (id == null) actor.requireScope(null);
            if (edit.parentId()!=null || edit.ianaZone()==null) throw invalid("A campus needs a time zone and no parent");
            try { ZoneId.of(edit.ianaZone()); } catch (DateTimeException e) { throw invalid("Unknown time zone"); }
            if (id == null) return db.sql("insert into campuses(tenant_id,name,iana_zone) values (?,?,?) returning id")
                    .params(actor.tenant(),name,edit.ianaZone()).query(UUID.class).single();
            db.sql("update campuses set name=?,iana_zone=? where tenant_id=? and id=?")
                    .params(name,edit.ianaZone(),actor.tenant(),id).update();
        } else {
            Kind parent = kind == Kind.LABORATORY ? Kind.DEPARTMENT : Kind.CAMPUS;
            if (edit.parentId()==null) throw invalid("Choose a parent unit");
            get(actor,parent,edit.parentId());
            String parentColumn = parent == Kind.CAMPUS ? "campus_id" : "department_id";
            if (id == null) return db.sql("insert into "+kind.table+"(tenant_id,name,"+parentColumn+") values (?,?,?) returning id")
                    .params(actor.tenant(),name,edit.parentId()).query(UUID.class).single();
            db.sql("update "+kind.table+" set name=? where tenant_id=? and id=?").params(name,actor.tenant(),id).update();
        }
        return id;
    }
    private static ResponseStatusException invalid(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST,message); }
}
