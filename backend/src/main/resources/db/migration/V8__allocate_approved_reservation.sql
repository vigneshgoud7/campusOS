-- The exception block is a PostgreSQL subtransaction. A calendar conflict can
-- therefore commit alongside the final approval without rolling back the decision.
CREATE FUNCTION allocate_reservation(p_tenant uuid, p_reservation uuid)
RETURNS boolean LANGUAGE plpgsql SECURITY INVOKER SET search_path FROM CURRENT AS $$
DECLARE
    booking reservations%ROWTYPE;
    resource_status text;
    violated text;
BEGIN
    SELECT * INTO STRICT booking FROM reservations
      WHERE tenant_id=p_tenant AND id=p_reservation FOR UPDATE;
    IF booking.state <> 'IN_REVIEW' THEN
        RAISE EXCEPTION 'Reservation is no longer pending';
    END IF;
    SELECT status INTO STRICT resource_status FROM resources
      WHERE tenant_id=p_tenant AND id=booking.resource_id FOR UPDATE;
    IF resource_status <> 'ACTIVE' OR lower(booking.requested_slot) < clock_timestamp() THEN
        RETURN false;
    END IF;
    BEGIN
        INSERT INTO allocations(tenant_id,resource_id,reservation_id,slot)
          VALUES (p_tenant,booking.resource_id,booking.id,booking.requested_slot);
    EXCEPTION WHEN exclusion_violation THEN
        GET STACKED DIAGNOSTICS violated = CONSTRAINT_NAME;
        IF violated NOT IN ('exclusive_resource_allocation','closed_resource_interval') THEN RAISE; END IF;
        RETURN false;
    END;
    RETURN true;
END;
$$;
REVOKE ALL ON FUNCTION allocate_reservation(uuid,uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION allocate_reservation(uuid,uuid) TO campusos_runtime;
CREATE INDEX reservation_calendar ON reservations(tenant_id,resource_id,state);
