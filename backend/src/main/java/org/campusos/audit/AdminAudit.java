package org.campusos.audit;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class AdminAudit {
    private final JdbcClient db;
    private final ObjectMapper mapper;
    public AdminAudit(JdbcClient db,ObjectMapper mapper) { this.db=db; this.mapper=mapper; }
    public void record(UUID tenant,UUID member,String action,String kind,UUID target,Object details) {
        db.sql("""
                insert into audit_events(tenant_id,actor_id,action,target_kind,target_id,trace_id,changes)
                values (?,?,?,?,?,?,?::jsonb)
                """).params(tenant,member,action,kind,target,UUID.randomUUID().toString(),mapper.writeValueAsString(details)).update();
    }
}
