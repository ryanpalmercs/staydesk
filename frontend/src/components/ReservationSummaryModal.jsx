import StatusBadge from './StatusBadge'
import Modal from './Modal'
import { formatGuestName } from '../utils/guestName'
import { actionsFor } from './reservation-actions/reservationActions'
import ReservationActionButtons, { PaymentNeededBadge } from './reservation-actions/ReservationActionButtons'

function formatDate(str) {
    return new Date(str + 'T12:00:00').toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric' })
}

// A reservation opened from the Dashboard or Calendar: who, where, when, and the same actions the
// Reservations list offers (#532). Picking an action closes this and starts it.
function ReservationSummaryModal({ reservation, guest, roomLabel, context, onRun, onClose }) {
    const blocked = actionsFor(reservation, context).find(a => a.blockedReason)

    return (
        <Modal onClose={onClose} size="lg-xl">
            <div className="flex items-start justify-between mb-4">
                <div>
                    <h2 className="text-lg font-semibold text-black">
                        {formatGuestName(guest)}
                    </h2>
                    <p className="text-sm text-muted">{roomLabel}</p>
                </div>
                <div className="flex flex-col items-end gap-1">
                    <StatusBadge status={reservation.status} />
                    <PaymentNeededBadge reservation={reservation} owing={context.owing} />
                </div>
            </div>

            <div className="flex justify-center gap-3 mb-6">
                <p className="text-sm text-black">
                    {formatDate(reservation.checkInDate)} → {formatDate(reservation.checkOutDate)}
                </p>
                {reservation.confirmationCode && (
                    <p className="text-sm text-muted">Confirmation #{reservation.confirmationCode}</p>
                )}
            </div>

            <ReservationActionButtons reservation={reservation} context={context} variant="buttons" onRun={(key, r) => { onClose(); onRun(key, r) }} />

            {blocked && <p className="text-sm text-error text-center mt-3">{blocked.blockedReason}</p>}

            <div className="flex justify-center mt-4">
                <button onClick={onClose} className="btn btn-secondary">Close</button>
            </div>
        </Modal>
    )
}

export default ReservationSummaryModal
