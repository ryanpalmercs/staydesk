-- Clears everything the smoke tests create, keeping reference data (room types, rooms, rates,
-- extras, settings). CASCADE also clears the rows that hang off these: folio lines, payments,
-- door codes, approvals, check-in links and so on. Rooms are put back to available afterwards by
-- re-running the dev seed. The audit trail is cleared too: reservation IDs restart, and a new
-- reservation 1 mustn't show the last run's history.
TRUNCATE reservations, folios, guests, rate_overrides, audit_events, pin_attempts RESTART IDENTITY CASCADE;
