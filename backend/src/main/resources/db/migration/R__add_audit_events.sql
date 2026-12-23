-- Who did what (#507). Append-only: one row per action, never updated or deleted, so the whole
-- history survives (columns like updated_by would only show the last person). actor_name is kept
-- as text so it still reads right after an employee is removed. details holds IDs and the names
-- of changed fields, never guest PII.
CREATE TABLE IF NOT EXISTS audit_events
(
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    actor_account_id    UUID,
    actor_name          VARCHAR     NOT NULL,
    action              VARCHAR     NOT NULL,
    entity_type         VARCHAR     NOT NULL,
    entity_id           VARCHAR,
    reservation_id      INT,
    folio_id            INT,
    amount              DECIMAL(10, 2),
    manager_approval_id INT,
    details             JSONB
);

CREATE INDEX IF NOT EXISTS idx_audit_events_reservation_id ON audit_events (reservation_id);
CREATE INDEX IF NOT EXISTS idx_audit_events_folio_id ON audit_events (folio_id);
