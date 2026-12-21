ALTER TABLE maintenance_tickets
    ADD CONSTRAINT maintenance_ticket_resource_key UNIQUE (tenant_id, resource_id, id);

ALTER TABLE resource_closures
    ADD CONSTRAINT closure_ticket_resource_fkey FOREIGN KEY (tenant_id, resource_id, ticket_id)
        REFERENCES maintenance_tickets (tenant_id, resource_id, id),
    DROP CONSTRAINT resource_closures_tenant_id_ticket_id_fkey;
