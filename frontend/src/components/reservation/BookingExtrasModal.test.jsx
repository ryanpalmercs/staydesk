import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import BookingExtrasModal from './BookingExtrasModal'

vi.mock('../../api/extrasApi', () => ({ quoteExtrasForStay: vi.fn() }))

import { quoteExtrasForStay } from '../../api/extrasApi'

const EXTRAS = [
    { id: 1, name: 'Pet Fee', price: 25, billingType: 'PER_NIGHT' },
    { id: 2, name: 'Late Checkout', price: 20, billingType: 'FLAT' }
]

// Prices like the server does over the given dates, with no tax.
function fakeQuote(checkIn, checkOut, selections) {
    const nights = (new Date(checkOut) - new Date(checkIn)) / 86400000
    const lines = selections.map(({ extraId, quantity }) => {
        const extra = EXTRAS.find(e => e.id === extraId)
        const perNight = extra.billingType === 'PER_NIGHT' ? nights : null
        const subtotal = extra.price * quantity * (perNight ?? 1)
        return { extraId, name: extra.name, quantity, unitPrice: extra.price, nights: perNight, subtotal, tax: 0, total: subtotal }
    })
    return Promise.resolve({ data: { lines, total: lines.reduce((sum, l) => sum + l.total, 0) } })
}

function renderModal(props = {}) {
    const handlers = { onChoose: vi.fn(), onClose: vi.fn() }
    const view = render(<BookingExtrasModal extras={EXTRAS} checkInDate="2027-01-05" checkOutDate="2027-01-07" staged={[]} {...handlers} {...props} />)
    return { ...handlers, ...view }
}

describe('BookingExtrasModal', () => {
    beforeEach(() => {
        quoteExtrasForStay.mockImplementation(fakeQuote)
    })

    afterEach(() => {
        vi.clearAllMocks()
    })

    it('prices the ticked extras over the booking\'s dates and hands them back to the booking', async () => {
        const user = userEvent.setup()
        const { onChoose } = renderModal()

        await user.click(screen.getByRole('checkbox', { name: /Pet Fee/ }))
        await user.click(await screen.findByRole('button', { name: 'Add $50.00 to Booking' }))

        expect(quoteExtrasForStay).toHaveBeenCalledWith('2027-01-05', '2027-01-07', [{ extraId: 1, quantity: 1 }])
        expect(onChoose).toHaveBeenCalledWith([{ extraId: 1, name: 'Pet Fee', price: 25, billingType: 'PER_NIGHT', quantity: 1 }])
    })

    it('opens with what the booking already has, and can take it all off', async () => {
        const user = userEvent.setup()
        const { onChoose } = renderModal({
            staged: [{ extraId: 2, name: 'Late Checkout', price: 20, billingType: 'FLAT', quantity: 2 }]
        })

        expect(screen.getByRole('checkbox', { name: /Late Checkout/ })).toBeChecked()
        expect(await screen.findByRole('button', { name: 'Add $40.00 to Booking' })).toBeInTheDocument()

        await user.click(screen.getByRole('checkbox', { name: /Late Checkout/ }))
        await user.click(screen.getByRole('button', { name: 'Remove Extras' }))

        expect(onChoose).toHaveBeenCalledWith([])
    })

    it('asks for the dates before showing a total', async () => {
        const user = userEvent.setup()
        renderModal({ checkInDate: '', checkOutDate: '' })

        await user.click(screen.getByRole('checkbox', { name: /Pet Fee/ }))

        expect(screen.getByText('Pick the dates to see the total.')).toBeInTheDocument()
        expect(quoteExtrasForStay).not.toHaveBeenCalled()
    })

    it('re-prices when the dates change', async () => {
        const user = userEvent.setup()
        const { rerender, onChoose, onClose } = renderModal()

        await user.click(screen.getByRole('checkbox', { name: /Pet Fee/ }))
        await screen.findByRole('button', { name: 'Add $50.00 to Booking' })

        rerender(<BookingExtrasModal extras={EXTRAS} checkInDate="2027-01-05" checkOutDate="2027-01-09" staged={[]} onChoose={onChoose} onClose={onClose} />)

        expect(await screen.findByRole('button', { name: 'Add $100.00 to Booking' })).toBeInTheDocument()
    })
})
