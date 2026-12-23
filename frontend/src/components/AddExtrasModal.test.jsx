import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import AddExtrasModal from './AddExtrasModal'

vi.mock('../api/extrasApi', () => ({ getExtras: vi.fn() }))
vi.mock('../api/folioApi', () => ({ getFolioByReservationId: vi.fn(), addFolioItem: vi.fn(), quoteExtras: vi.fn() }))

import { getExtras } from '../api/extrasApi'
import { addFolioItem, getFolioByReservationId, quoteExtras } from '../api/folioApi'

const EXTRAS = [
    { id: 1, name: 'Pet Fee', price: 25, billingType: 'PER_NIGHT' },
    { id: 2, name: 'Late Checkout', price: 20, billingType: 'FLAT' }
]

// Prices like the server does, for a 3-night stay with no tax.
function fakeQuote(folioId, selections) {
    const lines = selections.map(({ extraId, quantity }) => {
        const extra = EXTRAS.find(e => e.id === extraId)
        const nights = extra.billingType === 'PER_NIGHT' ? 3 : null
        const subtotal = extra.price * quantity * (nights ?? 1)
        return { extraId, name: extra.name, quantity, unitPrice: extra.price, nights, subtotal, tax: 0, total: subtotal }
    })
    return Promise.resolve({ data: { lines, total: lines.reduce((sum, l) => sum + l.total, 0) } })
}

function renderModal() {
    const onClose = vi.fn()
    render(<AddExtrasModal reservation={{ id: 21 }} guestName="JANE DOE" onClose={onClose} />)
    return onClose
}

describe('AddExtrasModal', () => {
    beforeEach(() => {
        getExtras.mockResolvedValue({ data: EXTRAS })
        getFolioByReservationId.mockResolvedValue({ data: { id: 9 } })
        quoteExtras.mockImplementation(fakeQuote)
        addFolioItem.mockResolvedValue({})
    })

    afterEach(() => {
        vi.clearAllMocks()
    })

    it('lists the extras as a checklist with their prices', async () => {
        renderModal()

        expect(await screen.findByRole('checkbox', { name: /Pet Fee/ })).not.toBeChecked()
        expect(screen.getByText('$25.00 a night')).toBeInTheDocument()
        expect(screen.getByText('$20.00 each')).toBeInTheDocument()
        expect(screen.getByRole('button', { name: 'Add to Stay' })).toBeDisabled()
    })

    it('keeps a running total as extras are ticked and their quantities change', async () => {
        const user = userEvent.setup()
        renderModal()

        await user.click(await screen.findByRole('checkbox', { name: /Pet Fee/ }))
        const total = await screen.findByLabelText('Running total')
        expect(within(total).getByText('Pet Fee · 3 nights × $25.00')).toBeInTheDocument()
        expect(screen.getByRole('button', { name: 'Add $75.00 to Stay' })).toBeEnabled()

        await user.click(screen.getByRole('button', { name: 'Increase Pet Fee' }))
        await user.click(screen.getByRole('checkbox', { name: /Late Checkout/ }))

        expect(await screen.findByRole('button', { name: 'Add $170.00 to Stay' })).toBeInTheDocument()
        expect(within(screen.getByLabelText('Running total')).getByText('Pet Fee × 2 · 3 nights × $25.00')).toBeInTheDocument()
        expect(within(screen.getByLabelText('Running total')).getByText('Late Checkout · $20.00 each')).toBeInTheDocument()
    })

    it('adds every ticked extra to the folio and says what was added', async () => {
        const user = userEvent.setup()
        const onClose = renderModal()

        await user.click(await screen.findByRole('checkbox', { name: /Pet Fee/ }))
        await user.click(screen.getByRole('checkbox', { name: /Late Checkout/ }))
        await user.click(await screen.findByRole('button', { name: 'Add $95.00 to Stay' }))

        expect(addFolioItem).toHaveBeenCalledWith(9, 1, 1)
        expect(addFolioItem).toHaveBeenCalledWith(9, 2, 1)
        expect(await screen.findByText('Added Pet Fee, Late Checkout for JANE DOE.')).toBeInTheDocument()
        expect(screen.getByText(/\$95\.00 was added to what they owe/)).toBeInTheDocument()

        await user.click(screen.getByRole('button', { name: 'Done' }))
        expect(onClose).toHaveBeenCalledWith(true)
    })

    it('stops at a failure, says what was already added, and unticks it so a retry doesn\'t add it twice', async () => {
        const user = userEvent.setup()
        addFolioItem.mockResolvedValueOnce({}).mockRejectedValueOnce({ response: { status: 409 } })
        renderModal()

        await user.click(await screen.findByRole('checkbox', { name: /Pet Fee/ }))
        await user.click(screen.getByRole('checkbox', { name: /Late Checkout/ }))
        await user.click(await screen.findByRole('button', { name: 'Add $95.00 to Stay' }))

        expect(await screen.findByText("Couldn't add Late Checkout: the folio is closed. Already added: Pet Fee.")).toBeInTheDocument()
        expect(screen.getByRole('checkbox', { name: /Pet Fee/ })).not.toBeChecked()
        expect(screen.getByRole('checkbox', { name: /Late Checkout/ })).toBeChecked()
    })

    it('closes without refreshing when nothing was added', async () => {
        const user = userEvent.setup()
        const onClose = renderModal()

        await screen.findByRole('checkbox', { name: /Pet Fee/ })
        await user.click(screen.getByRole('button', { name: 'Cancel' }))

        expect(onClose).toHaveBeenCalledWith(false)
    })
})
