-- One row per action a manager approved with their PIN (#501): the employee who asked for it (the
-- signed-in front desk) and the manager who approved it. The audit trail (#507) links to these rows.
CREATE TABLE IF NOT EXISTS manager_approvals
(
    id                   SERIAL PRIMARY KEY,
    action               VARCHAR     NOT NULL,
    reservation_id       INT REFERENCES reservations (id) ON DELETE SET NULL,
    folio_id             INT REFERENCES folios (id) ON DELETE SET NULL,
    requester_employee_id UUID        NOT NULL REFERENCES employees (id),
    approver_employee_id  UUID        NOT NULL REFERENCES employees (id),
    amount               NUMERIC(10, 2),
    details              VARCHAR,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_manager_approvals_reservation_id ON manager_approvals (reservation_id);
