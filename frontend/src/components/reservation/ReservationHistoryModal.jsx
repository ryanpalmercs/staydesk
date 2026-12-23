import { useEffect, useState } from "react"
import { getReservationHistory } from "../../api/reservationApi"
import Modal from "../Modal"

const ACTION_LABELS = {
    BOOKED: 'Booked',
    EDITED: 'Edited',
    CHECKED_IN: 'Checked in',
    CHECKED_OUT: 'Checked out',
    CANCELLED: 'Cancelled',
    NO_SHOW: 'Marked no-show',
    ROOM_ASSIGNED: 'Room assigned',
    MOVED_ROOM: 'Moved rooms',
    EXTENDED: 'Stay extended',
    SHORTENED: 'Stay shortened',
    CHARGED: 'Charged',
    REFUNDED: 'Refunded',
    PAPER_STAY_ENTERED: 'Entered from paper',
    EXTRA_ADDED: 'Extra added',
    INCIDENT_CHARGE_REQUESTED: 'Incident charge requested',
    INCIDENT_CHARGE_APPROVED: 'Incident charge approved',
    INCIDENT_CHARGE_REJECTED: 'Incident charge rejected',
    LEGAL_HOLD_SET: 'Legal hold set',
    LEGAL_HOLD_CLEARED: 'Legal hold cleared',
    DELETED: 'Deleted',
    PIN_LOCKED_OUT: 'PIN locked out'
}

// Actions where the amount is money going back to the guest.
const REFUND_ACTIONS = new Set(['CANCELLED', 'NO_SHOW', 'SHORTENED', 'EDITED', 'REFUNDED'])

function money(amount) {
    return `$${Number(amount).toFixed(2)}`
}

// The parts of an event's details worth reading, in plain words. IDs of rooms are shown as room
// numbers; anything else internal is left out.
export function describeDetails(entry, roomNumberById = {}) {
    const d = entry.details ?? {}
    const room = id => roomNumberById[id] != null ? `Room ${roomNumberById[id]}` : 'another room'
    const parts = []

    if (d.changes) parts.push(d.changes)
    if (d.checkOutDate) parts.push(`Checkout ${d.checkOutDate.replace('->', '→')}`)
    if (d.fromRoomId != null) parts.push(`${room(d.fromRoomId)} → ${room(d.toRoomId)}`)
    else if (d.toRoomId != null) parts.push(room(d.toRoomId))
    if (d.roomId != null) parts.push(room(d.roomId))
    if (d.forfeitedFirstNight) parts.push('first night kept (inside the cancellation window)')
    if (d.leftEarly) parts.push('left early')
    if (d.channel) parts.push(d.channel === 'WALK_IN' ? 'walk-in' : d.channel.toLowerCase())
    if (d.multiRoomBooking) parts.push('part of a multi-room booking')
    if (d.payment) parts.push({ PAID_IN_FULL: 'paid in full', PARTIAL: 'part paid', UNPAID: 'not paid yet' }[d.payment] ?? d.payment)
    if (d.stayTotal != null && d.systemPrice != null && Number(d.stayTotal) !== Number(d.systemPrice)) {
        parts.push(`paper price ${money(d.stayTotal)} (system ${money(d.systemPrice)})`)
    }
    if (d.for) parts.push(d.for)
    if (d.method) parts.push(d.method)
    if (d.charged === false) parts.push('the charge failed')

    return parts.join(' · ')
}

// A reservation's history: who did what and when, with amounts and the approving manager.
function ReservationHistoryModal({ reservationId, roomNumberById, onClose }) {
    const [entries, setEntries] = useState(null)
    const [error, setError] = useState(null)

    useEffect(() => {
        getReservationHistory(reservationId)
            .then(res => setEntries(res.data ?? []))
            .catch(() => setError("Couldn't load the history."))
    }, [reservationId])

    return (
        <Modal onClose={onClose} size="md">
            <h2 className="text-lg text-black font-semibold mb-4">History</h2>

            {error && <p className="text-sm text-error">{error}</p>}
            {!error && entries === null && <p className="text-sm text-muted">Loading...</p>}
            {entries?.length === 0 && (
                <p className="text-sm text-muted">Nothing recorded yet. History starts with 3.0.0, so older stays have none.</p>
            )}

            {entries?.length > 0 && (
                <ol className="flex flex-col gap-3 max-h-96 overflow-y-auto">
                    {entries.map(entry => {
                        const details = describeDetails(entry, roomNumberById)
                        return (
                            <li key={entry.id} className="border-b border-tan pb-2">
                                <div className="flex justify-between gap-3 text-sm">
                                    <span className="text-black font-medium">
                                        {ACTION_LABELS[entry.action] ?? entry.action}
                                        {entry.amount != null && Number(entry.amount) !== 0 && (
                                            <span className="font-normal">
                                                {' '}{REFUND_ACTIONS.has(entry.action) ? `${money(entry.amount)} refunded` : money(entry.amount)}
                                            </span>
                                        )}
                                    </span>
                                    <span className="text-muted whitespace-nowrap">{new Date(entry.occurredAt).toLocaleString()}</span>
                                </div>
                                <p className="text-xs text-muted">
                                    by {entry.actorName}
                                    {entry.approverName && `, approved by ${entry.approverName}`}
                                </p>
                                {details && <p className="text-xs text-muted">{details}</p>}
                            </li>
                        )
                    })}
                </ol>
            )}

            <div className="flex justify-end mt-4">
                <button type="button" onClick={onClose} className="btn btn-secondary">Close</button>
            </div>
        </Modal>
    )
}

export default ReservationHistoryModal
