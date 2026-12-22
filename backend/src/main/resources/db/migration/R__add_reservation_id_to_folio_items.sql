-- Links each folio line to the reservation it belongs to, so a multi-room booking's shared folio
-- can be repriced one room at a time (#501). Lines posted before this, and folio-level lines, stay
-- NULL. ON DELETE SET NULL keeps the folio's history when a reservation row is deleted.
ALTER TABLE folio_items
    ADD COLUMN IF NOT EXISTS reservation_id INT REFERENCES reservations (id) ON DELETE SET NULL;

CREATE INDEX IF NOT EXISTS idx_folio_items_reservation_id ON folio_items (reservation_id);
