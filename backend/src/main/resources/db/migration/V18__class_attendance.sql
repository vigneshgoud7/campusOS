ALTER TABLE subject_offerings ADD UNIQUE (tenant_id,id,section_id);
ALTER TABLE teaching_sessions ADD UNIQUE (tenant_id,id);
ALTER TABLE teaching_sessions ADD COLUMN offering_id uuid,
    ADD FOREIGN KEY (tenant_id,offering_id,section_id) REFERENCES subject_offerings(tenant_id,id,section_id);

CREATE TABLE section_history (
    tenant_id uuid NOT NULL,
    student_id uuid NOT NULL,
    section_id uuid NOT NULL,
    started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    ended_at timestamptz,
    FOREIGN KEY (tenant_id,student_id) REFERENCES memberships(tenant_id,id)
);
CREATE INDEX attendance_roster ON section_history(tenant_id,section_id,started_at);
-- The table owner backfills all existing colleges inside this migration transaction.
ALTER TABLE academic_enrolments NO FORCE ROW LEVEL SECURITY;
INSERT INTO section_history(tenant_id,student_id,section_id)
    SELECT tenant_id,student_id,section_id FROM academic_enrolments WHERE section_id IS NOT NULL;
ALTER TABLE academic_enrolments FORCE ROW LEVEL SECURITY;
CREATE FUNCTION track_section() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE t timestamptz := clock_timestamp();
BEGIN
    IF TG_OP='UPDATE' AND OLD.section_id IS NOT DISTINCT FROM NEW.section_id THEN RETURN NEW; END IF;
    IF TG_OP<>'INSERT' THEN
        UPDATE section_history SET ended_at=t WHERE tenant_id=OLD.tenant_id AND student_id=OLD.student_id
            AND section_id=OLD.section_id AND ended_at IS NULL;
    END IF;
    IF TG_OP<>'DELETE' AND NEW.section_id IS NOT NULL THEN
        INSERT INTO section_history(tenant_id,student_id,section_id,started_at)
            VALUES(NEW.tenant_id,NEW.student_id,NEW.section_id,t);
    END IF;
    RETURN NULL;
END $$;
CREATE TRIGGER track_student_section AFTER INSERT OR UPDATE OR DELETE ON academic_enrolments
    FOR EACH ROW EXECUTE FUNCTION track_section();

CREATE TABLE attendance_sheets (
    tenant_id uuid NOT NULL,
    session_id uuid NOT NULL,
    revision integer NOT NULL,
    submitted_at timestamptz,
    PRIMARY KEY(tenant_id,session_id),
    FOREIGN KEY(tenant_id,session_id) REFERENCES teaching_sessions(tenant_id,id)
);
CREATE TABLE attendance_marks (
    tenant_id uuid NOT NULL,
    session_id uuid NOT NULL,
    student_id uuid NOT NULL,
    present boolean,
    PRIMARY KEY(tenant_id,session_id,student_id),
    FOREIGN KEY(tenant_id,session_id) REFERENCES attendance_sheets(tenant_id,session_id),
    FOREIGN KEY(tenant_id,student_id) REFERENCES memberships(tenant_id,id)
);
CREATE INDEX student_attendance ON attendance_marks(tenant_id,student_id);
DO $$
DECLARE t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['section_history','attendance_sheets','attendance_marks'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY',t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY',t);
        EXECUTE format('CREATE POLICY tenant_boundary ON %I TO campusos_runtime
            USING (tenant_id=nullif(current_setting(''campusos.tenant_id'',true),'''')::uuid)
            WITH CHECK (tenant_id=nullif(current_setting(''campusos.tenant_id'',true),'''')::uuid)',t);
        EXECUTE format('GRANT SELECT,INSERT,UPDATE ON %I TO campusos_runtime',t);
    END LOOP;
END;
$$;
