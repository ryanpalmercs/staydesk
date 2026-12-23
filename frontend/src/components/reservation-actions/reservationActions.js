import { EXTEND_BLOCKED_MESSAGE, isExtendBlocked } from "../../utils/reservationAvailability"

// Which actions a reservation offers, in the order they're shown, on every screen that shows a
// reservation: the Reservations list, and the summary opened from the Dashboard and Calendar
// (#532). `context` is { role, owing, reservations }: the signed-in role, whether the stay's
// folio owes money, and all reservations (to tell whether a stay can be extended).

const FRONT_DESK_ROLES = ['ADMIN', 'MANAGER', 'FRONT_DESK']
const ACTIVE = ['CONFIRMED', 'CHECKED_IN']
const DELETABLE = ['CANCELLED', 'CHECKED_OUT', 'NO_SHOW']

const ACTIONS = [
    { key: 'collectPayment', label: 'Collect Payment', primary: true, when: (r, c) => c.owing && ACTIVE.includes(r.status) },
    { key: 'assignRoom', label: 'Assign Room', when: r => r.status === 'CONFIRMED' && r.roomId == null },
    { key: 'checkIn', label: 'Check In', primary: true, when: r => r.status === 'CONFIRMED' },
    { key: 'checkOut', label: 'Check Out', primary: true, when: r => r.status === 'CHECKED_IN' },
    {
        key: 'extendStay', label: 'Extend Stay', when: r => r.status === 'CHECKED_IN',
        blocked: (r, c) => isExtendBlocked(r, c.reservations) ? EXTEND_BLOCKED_MESSAGE : null
    },
    { key: 'addExtras', label: 'Add Extras', when: r => r.status === 'CHECKED_IN' },
    { key: 'moveRoom', label: 'Move Room', when: r => r.status === 'CHECKED_IN' },
    { key: 'doorCode', label: 'Door Code', when: r => r.status === 'CHECKED_IN' },
    { key: 'edit', label: 'Edit', when: () => true },
    { key: 'cancel', label: 'Cancel', when: r => r.status === 'CONFIRMED' },
    { key: 'viewFolio', label: 'View Folio', when: r => r.status === 'CHECKED_IN' || r.status === 'CHECKED_OUT' },
    { key: 'history', label: 'History', when: () => true },
    { key: 'delete', label: 'Delete', when: (r, c) => c.role === 'ADMIN' && DELETABLE.includes(r.status) }
]

// [{ key, label, primary, blockedReason }] for this reservation. An action with a blockedReason
// is shown but can't be used (Extend Stay when the room is taken after checkout). Only front desk
// and up act on reservations; Housekeeping (on the Calendar) only looks. The backend refuses
// their changes too.
export function actionsFor(reservation, context) {
    if (!FRONT_DESK_ROLES.includes(context.role)) {
        return []
    }

    return ACTIONS
        .filter(action => action.when(reservation, context))
        .map(action => ({
            key: action.key,
            label: action.label,
            primary: Boolean(action.primary),
            blockedReason: action.blocked ? action.blocked(reservation, context) : null
        }))
}

// The "Payment needed" badge: the stay owes money and isn't expected to pay later. A guest in a
// room, or a walk-in, should have paid; a phone booking pays at check-in (#355).
export function needsPayment(reservation, owing) {
    return owing && (reservation.status === 'CHECKED_IN' || (reservation.status === 'CONFIRMED' && reservation.channel === 'WALK_IN'))
}
