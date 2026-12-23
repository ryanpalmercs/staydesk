import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import CollectPaymentModal from './CollectPaymentModal'

vi.mock('../api/reservationApi', () => ({
    getStayBalance: vi.fn(),
    collectPayment: vi.fn()
}))
// PaymentMethodStep's own APIs, which import lib/supabase.js (it throws at import time in Vitest).
vi.mock('../api/posDeviceApi', () => ({
    getPosDevices: vi.fn(),
    getPosDeviceConfig: vi.fn(),
    checkPosDeviceHealth: vi.fn()
}))
vi.mock('../api/settingsApi', () => ({
    getPropertySetting: vi.fn()
}))
// Stand-ins for the card forms, so a test can "submit" a card without Accept.js or a terminal.
vi.mock('./AcceptJsCardForm', () => ({
    default: ({ onCapture }) => <button type="button" onClick={() => onCapture('tok-1').catch(() => {})}>Typed-in card form</button>
}))
vi.mock('./TerminalOrRecordOnlyPayment', () => ({
    TerminalPaymentForm: () => <p>Terminal form</p>,
    RecordOnlyPaymentForm: () => <p>Record-only form</p>,
    AmountBanner: () => null
}))

import { collectPayment, getStayBalance } from '../api/reservationApi'
import { getPosDeviceConfig, getPosDevices } from '../api/posDeviceApi'
import { getPropertySetting } from '../api/settingsApi'

const RESERVATION = { id: 21 }

function balance(overrides = {}) {
    return { data: { total: 240, paid: 100, owed: 140, hasCardOnFile: false, ...overrides } }
}

function renderModal() {
    const handlers = { onSaved: vi.fn(), onClose: vi.fn() }
    render(<CollectPaymentModal reservation={RESERVATION} guestName="JANE DOE" {...handlers} />)
    return handlers
}

describe('CollectPaymentModal', () => {
    beforeEach(() => {
        getStayBalance.mockResolvedValue(balance())
        getPosDevices.mockResolvedValue({ data: [] })
        getPosDeviceConfig.mockResolvedValue({ data: { recordOnly: true } })
        getPropertySetting.mockResolvedValue({ data: { value: 'authorizenet' } })
    })

    afterEach(() => {
        vi.clearAllMocks()
    })

    it('shows what the stay owes and starts the amount at the full balance', async () => {
        renderModal()

        expect(await screen.findByText('$140.00')).toBeInTheDocument()
        expect(screen.getByText('$240.00')).toBeInTheDocument()
        expect(screen.getByLabelText(/Amount to pay now/)).toHaveValue('140.00')
    })

    it('records the whole balance as paid outside the system', async () => {
        const user = userEvent.setup()
        collectPayment.mockResolvedValue({ data: { total: 240, paid: 240, owed: 0, hasCardOnFile: false } })
        renderModal()

        await user.click(await screen.findByRole('button', { name: 'Paid Outside the System' }))
        await user.click(screen.getByRole('button', { name: 'Record $140.00 Paid' }))

        expect(collectPayment).toHaveBeenCalledWith(21, { method: 'OUTSIDE_SYSTEM', amount: '140.00' })
        expect(await screen.findByText('Nothing more is owed on this stay.')).toBeInTheDocument()
    })

    it('takes part of the balance and says what is still owed', async () => {
        const user = userEvent.setup()
        collectPayment.mockResolvedValue({ data: { total: 240, paid: 150, owed: 90, hasCardOnFile: false } })
        renderModal()

        const amount = await screen.findByLabelText(/Amount to pay now/)
        await user.clear(amount)
        await user.type(amount, '50')
        await user.click(screen.getByRole('button', { name: 'Paid Outside the System' }))
        await user.click(screen.getByRole('button', { name: 'Record $50.00 Paid' }))

        expect(collectPayment).toHaveBeenCalledWith(21, { method: 'OUTSIDE_SYSTEM', amount: '50.00' })
        expect(await screen.findByText('$90.00 is still owed.')).toBeInTheDocument()
    })

    it('refuses more than is owed before sending anything', async () => {
        const user = userEvent.setup()
        renderModal()

        const amount = await screen.findByLabelText(/Amount to pay now/)
        await user.clear(amount)
        await user.type(amount, '200')
        await user.click(screen.getByRole('button', { name: 'Paid Outside the System' }))

        expect(screen.getByText("That's more than the $140.00 owed.")).toBeInTheDocument()
        expect(collectPayment).not.toHaveBeenCalled()
    })

    it('offers the card on file only when there is one', async () => {
        renderModal()
        await screen.findByText('$140.00')
        expect(screen.queryByRole('button', { name: 'Card on File' })).not.toBeInTheDocument()
    })

    it('charges the card on file', async () => {
        const user = userEvent.setup()
        getStayBalance.mockResolvedValue(balance({ hasCardOnFile: true }))
        collectPayment.mockResolvedValue({ data: { total: 240, paid: 240, owed: 0, hasCardOnFile: true } })
        renderModal()

        await user.click(await screen.findByRole('button', { name: 'Card on File' }))
        await user.click(screen.getByRole('button', { name: 'Charge $140.00' }))

        expect(collectPayment).toHaveBeenCalledWith(21, { method: 'CARD_ON_FILE', amount: '140.00' })
    })

    it('charges a typed-in card, and never offers record-only alongside Paid Outside the System', async () => {
        const user = userEvent.setup()
        collectPayment.mockResolvedValue({ data: { total: 240, paid: 240, owed: 0, hasCardOnFile: false } })
        renderModal()

        await user.click(await screen.findByRole('button', { name: 'Card' }))
        await user.click(await screen.findByRole('button', { name: 'Typed-in card form' }))

        expect(screen.queryByText('Record-only form')).not.toBeInTheDocument()
        expect(collectPayment).toHaveBeenCalledWith(21, { method: 'CARD', paymentMethodId: 'tok-1', amount: '140.00' })
    })

    it('says so when nothing is owed', async () => {
        getStayBalance.mockResolvedValue(balance({ paid: 240, owed: 0 }))
        renderModal()

        expect(await screen.findByText('Nothing is owed on this stay.')).toBeInTheDocument()
        expect(screen.queryByRole('button', { name: 'Paid Outside the System' })).not.toBeInTheDocument()
    })
})
