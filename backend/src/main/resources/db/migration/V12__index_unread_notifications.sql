-- The unread count and mark-all operation share this predicate.
CREATE INDEX notifications_unread_by_recipient ON notifications (tenant_id, recipient_id)
    WHERE read_at IS NULL;
