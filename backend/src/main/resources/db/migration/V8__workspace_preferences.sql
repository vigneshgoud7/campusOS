ALTER TABLE memberships ADD COLUMN workspace_theme text NOT NULL DEFAULT 'SYSTEM'
    CHECK (workspace_theme IN ('SYSTEM', 'LIGHT', 'DARK'));
