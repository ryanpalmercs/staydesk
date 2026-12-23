import { describe, expect, it } from 'vitest'
import { actionsFor, needsPayment } from './reservationActions'

const FRONT_DESK = { role: 'FRONT_DESK', owing: false, reservations: [] }

function keys(reservation, context = FRONT_DESK) {
    return actionsFor({ id: 1, roomId: 3, roomTypeId: 2, checkOutDate: '2027-01-10', ...reservation }, context).map(a => a.key)
}

describe('actionsFor', () => {
    it('offers a booked stay check-in, editing, cancelling and its history', () => {
        expect(keys({ status: 'CONFIRMED' })).toEqual(['checkIn', 'edit', 'cancel', 'history'])
    })

    it('offers Assign Room first when a booking has no room yet', () => {
        expect(keys({ status: 'CONFIRMED', roomId: null })).toEqual(['assignRoom', 'checkIn', 'edit', 'cancel', 'history'])
    })

    it('offers a checked-in guest everything for a stay in progress', () => {
        expect(keys({ status: 'CHECKED_IN' })).toEqual(
            ['checkOut', 'extendStay', 'addExtras', 'moveRoom', 'doorCode', 'edit', 'viewFolio', 'history'])
    })

    it('puts Collect Payment first when an active stay owes money, and never on a finished one', () => {
        const owing = { ...FRONT_DESK, owing: true }
        expect(keys({ status: 'CONFIRMED' }, owing)[0]).toBe('collectPayment')
        expect(keys({ status: 'CHECKED_IN' }, owing)[0]).toBe('collectPayment')
        expect(keys({ status: 'CHECKED_OUT' }, owing)).not.toContain('collectPayment')
    })

    it('offers a finished stay its folio and history; only an admin can delete it', () => {
        expect(keys({ status: 'CHECKED_OUT' })).toEqual(['edit', 'viewFolio', 'history'])
        expect(keys({ status: 'CHECKED_OUT' }, { ...FRONT_DESK, role: 'ADMIN' })).toEqual(['edit', 'viewFolio', 'history', 'delete'])
        expect(keys({ status: 'CANCELLED' }, { ...FRONT_DESK, role: 'ADMIN' })).toContain('delete')
        expect(keys({ status: 'NO_SHOW' }, { ...FRONT_DESK, role: 'MANAGER' })).not.toContain('delete')
    })

    it('offers Housekeeping and other roles nothing: they can only look', () => {
        for (const role of ['HOUSEKEEPING', 'EMPLOYEE', undefined]) {
            for (const status of ['CONFIRMED', 'CHECKED_IN', 'CHECKED_OUT']) {
                expect(keys({ status }, { ...FRONT_DESK, role, owing: true })).toEqual([])
            }
        }
    })

    it('offers managers and admins the same actions as the front desk', () => {
        for (const role of ['MANAGER', 'ADMIN']) {
            expect(keys({ status: 'CHECKED_IN' }, { ...FRONT_DESK, role })).toEqual(keys({ status: 'CHECKED_IN' }))
        }
    })

    it('marks Check In, Check Out and Collect Payment as the main actions', () => {
        const primary = actionsFor({ id: 1, status: 'CHECKED_IN', roomId: 3 }, { ...FRONT_DESK, owing: true })
            .filter(a => a.primary).map(a => a.key)
        expect(primary).toEqual(['collectPayment', 'checkOut'])
    })

    it('blocks Extend Stay, saying why, when the room is booked straight after checkout', () => {
        const stay = { id: 1, status: 'CHECKED_IN', roomId: 3, checkOutDate: '2027-01-10' }
        const next = { id: 2, status: 'CONFIRMED', roomId: 3, checkInDate: '2027-01-10', checkOutDate: '2027-01-12' }
        const extend = actionsFor(stay, { ...FRONT_DESK, reservations: [stay, next] }).find(a => a.key === 'extendStay')
        expect(extend.blockedReason).toBeTruthy()

        const free = actionsFor(stay, { ...FRONT_DESK, reservations: [stay] }).find(a => a.key === 'extendStay')
        expect(free.blockedReason).toBeNull()
    })
})

describe('needsPayment', () => {
    it('flags a checked-in guest or a booked walk-in who owes, not a phone booking paying at check-in', () => {
        expect(needsPayment({ status: 'CHECKED_IN', channel: 'PHONE' }, true)).toBe(true)
        expect(needsPayment({ status: 'CONFIRMED', channel: 'WALK_IN' }, true)).toBe(true)
        expect(needsPayment({ status: 'CONFIRMED', channel: 'PHONE' }, true)).toBe(false)
        expect(needsPayment({ status: 'CHECKED_IN', channel: 'WALK_IN' }, false)).toBe(false)
    })
})
