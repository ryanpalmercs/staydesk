import EditReservationModal from "./reservation/EditReservationModal"
import NewReservationModal from "./reservation/NewReservationModal"

// Booking a new stay and editing an existing one are separate screens; this picks the right one.
function ReservationModal({ reservation, onSaved, onClose }) {
    return reservation
        ? <EditReservationModal reservation={reservation} onSaved={onSaved} onClose={onClose} />
        : <NewReservationModal onSaved={onSaved} onClose={onClose} />
}

export default ReservationModal
