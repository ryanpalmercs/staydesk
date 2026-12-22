import { beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('./baseApi.js', () => ({ default: { post: vi.fn(() => Promise.resolve({ data: {} })) } }))

import api from './baseApi.js'
import { checkIn, checkInTerminal, extendStay, extendStayTerminal, payFullStayNow, payFullStayNowTerminal } from './reservationApi'

describe('reservationApi payment payloads', () => {
    beforeEach(() => vi.clearAllMocks())

    it('checks in with a card for incidentals and, when given, the room', () => {
        checkIn(1, 5, 'inc-tok', 'room-tok')
        expect(api.post).toHaveBeenCalledWith('/reservations/1/check-in', {
            roomId: 5,
            incidentalsPayment: { type: 'CARD', paymentMethodId: 'inc-tok' },
            roomPayment: { type: 'CARD', paymentMethodId: 'room-tok' }
        })
    })

    it('checks in with no room payment when the room is already paid', () => {
        checkIn(1, 5, 'inc-tok', null)
        expect(api.post.mock.calls[0][1].roomPayment).toBeNull()
    })

    it('checks in on a terminal through the same endpoint', () => {
        checkInTerminal(1, 5, 6)
        expect(api.post).toHaveBeenCalledWith('/reservations/1/check-in', {
            roomId: 5,
            incidentalsPayment: { type: 'TERMINAL', posDeviceId: 6 },
            roomPayment: { type: 'TERMINAL', posDeviceId: 6 }
        })
    })

    it('pays the full stay by card or terminal through one endpoint', () => {
        payFullStayNow(1, 'tok')
        payFullStayNowTerminal(1)
        expect(api.post).toHaveBeenNthCalledWith(1, '/reservations/1/pay-full-stay', { payment: { type: 'CARD', paymentMethodId: 'tok' } })
        expect(api.post).toHaveBeenNthCalledWith(2, '/reservations/1/pay-full-stay', { payment: { type: 'TERMINAL', posDeviceId: null } })
    })

    it('extends on the card on file or a terminal through one endpoint', () => {
        extendStay(1, '2026-07-20')
        extendStayTerminal(1, '2026-07-20', 6)
        expect(api.post).toHaveBeenNthCalledWith(1, '/reservations/1/extend', { checkOutDate: '2026-07-20', payment: { type: 'CARD_ON_FILE' } })
        expect(api.post).toHaveBeenNthCalledWith(2, '/reservations/1/extend', { checkOutDate: '2026-07-20', payment: { type: 'TERMINAL', posDeviceId: 6 } })
    })
})
