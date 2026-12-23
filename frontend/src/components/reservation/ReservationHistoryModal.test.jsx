import { render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

vi.mock('../../api/reservationApi', () => ({ getReservationHistory: vi.fn() }))

import { getReservationHistory } from '../../api/reservationApi'
import ReservationHistoryModal, { describeDetails } from './ReservationHistoryModal'

const ROOMS = { 5: 26, 6: 27 }

function entry(overrides) {
    return { id: 1, occurredAt: '2026-12-31T18:00:00Z', actorName: 'frontdesk', amount: null, approverName: null, details: {}, ...overrides }
}

describe('ReservationHistoryModal', () => {
    it('lists who did what, with amounts, refunds and the approving manager', async () => {
        getReservationHistory.mockResolvedValue({ data: [
            entry({ id: 1, action: 'BOOKED', details: { channel: 'PHONE' } }),
            entry({ id: 2, action: 'MOVED_ROOM', details: { toRoomId: 6, fromRoomId: 5 } }),
            entry({ id: 3, action: 'SHORTENED', amount: 105, approverName: 'manager1', details: { checkOutDate: '2026-07-13 -> 2026-07-12' } })
        ] })

        render(<ReservationHistoryModal reservationId={1} roomNumberById={ROOMS} onClose={vi.fn()} />)

        expect(await screen.findByText('Booked')).toBeInTheDocument()
        expect(screen.getByText('Room 26 → Room 27')).toBeInTheDocument()
        expect(screen.getByText('$105.00 refunded')).toBeInTheDocument()
        expect(screen.getByText('by frontdesk, approved by manager1')).toBeInTheDocument()
        expect(screen.getByText('Checkout 2026-07-13 → 2026-07-12')).toBeInTheDocument()
    })

    it('explains an empty history', async () => {
        getReservationHistory.mockResolvedValue({ data: [] })

        render(<ReservationHistoryModal reservationId={1} roomNumberById={ROOMS} onClose={vi.fn()} />)

        expect(await screen.findByText(/Nothing recorded yet/)).toBeInTheDocument()
    })

    it('says so when the history can\'t be loaded', async () => {
        getReservationHistory.mockRejectedValueOnce(new Error('down'))

        render(<ReservationHistoryModal reservationId={1} roomNumberById={ROOMS} onClose={vi.fn()} />)

        expect(await screen.findByText("Couldn't load the history.")).toBeInTheDocument()
    })
})

describe('describeDetails', () => {
    it('reads a paper stay in plain words', () => {
        expect(describeDetails(entry({ action: 'PAPER_STAY_ENTERED', details: { stayTotal: 300, systemPrice: 320, payment: 'PARTIAL' } })))
            .toBe('part paid · paper price $300.00 (system $320.00)')
    })

    it('says how a payment toward the stay was made', () => {
        expect(describeDetails(entry({ action: 'CHARGED', details: { for: 'payment toward stay', method: 'paid outside the system' } })))
            .toBe('payment toward stay · paid outside the system')
    })

    it('marks a late cancellation and a failed incident charge', () => {
        expect(describeDetails(entry({ details: { forfeitedFirstNight: true } }))).toBe('first night kept (inside the cancellation window)')
        expect(describeDetails(entry({ details: { charged: false } }))).toBe('the charge failed')
    })
})
