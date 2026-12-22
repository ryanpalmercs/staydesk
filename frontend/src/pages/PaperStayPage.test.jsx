import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('../api/roomApi', () => ({
    getRooms: vi.fn(() => Promise.resolve({ data: [
        { id: 5, roomNumber: 26, status: 'AVAILABLE' },
        { id: 6, roomNumber: 27, status: 'MAINTENANCE' }
    ] }))
}))
vi.mock('../api/reservationApi', () => ({
    recordPaperStay: vi.fn(),
    getReservationEstimateWithExtras: vi.fn(() => Promise.resolve({ data: { total: 320, nights: [{ amount: 80, basis: 'BASE' }] } }))
}))
vi.mock('../components/reservation/useReservationData', async importOriginal => ({
    ...(await importOriginal()),
    useReservationData: () => ({ guests: [{ id: 7, firstName: 'Ada', lastName: 'Lovelace', guestType: 'INDIVIDUAL' }], reloadGuests: vi.fn() })
}))
vi.mock('../components/reservation/GuestStep', () => ({
    default: ({ onChosen }) => <button type="button" onClick={() => onChosen(7)}>Pick Ada</button>
}))

import { recordPaperStay } from '../api/reservationApi'
import PaperStayPage from './PaperStayPage'

async function fillStay(user) {
    await user.click(await screen.findByRole('button', { name: 'Pick Ada' }))
    await user.selectOptions(await screen.findByRole('combobox'), '5')
    await user.type(screen.getByLabelText('Checked in'), '2026-12-20')
    await user.type(screen.getByLabelText('Checking out'), '2027-01-04')
}

describe('PaperStayPage', () => {
    beforeEach(() => recordPaperStay.mockReset())

    it('offers only rooms that aren\'t under maintenance', async () => {
        const user = userEvent.setup()
        render(<PaperStayPage />)
        await user.click(await screen.findByRole('button', { name: 'Pick Ada' }))

        expect(await screen.findByRole('option', { name: 'Room 26' })).toBeInTheDocument()
        expect(screen.queryByRole('option', { name: 'Room 27' })).not.toBeInTheDocument()
    })

    it('enters a partly paid stay at the paper price and says what was entered', async () => {
        const user = userEvent.setup()
        recordPaperStay.mockResolvedValue({ data: { confirmationCode: 'ABC123' } })
        render(<PaperStayPage />)

        await fillStay(user)
        await user.type(screen.getByLabelText(/Price charged on paper/), '300')
        await user.click(screen.getByLabelText(/Paid part of it/))
        await user.type(screen.getByLabelText('Amount paid'), '120')
        expect(screen.getByText('$180.00 will show as owing.')).toBeInTheDocument()
        await user.click(screen.getByRole('button', { name: 'Enter Stay' }))

        await waitFor(() => expect(recordPaperStay).toHaveBeenCalledWith({
            guestId: 7, roomId: 5, checkInDate: '2026-12-20', checkOutDate: '2027-01-04', guestCount: 1,
            paperTotal: 300, payment: 'PARTIAL', amountPaid: 120
        }))
        expect(await screen.findByText('Entered ADA LOVELACE in Room 26 (confirmation ABC123).')).toBeInTheDocument()
    })

    it('uses the system price when no paper price is given', async () => {
        const user = userEvent.setup()
        recordPaperStay.mockResolvedValue({ data: { confirmationCode: 'ABC123' } })
        render(<PaperStayPage />)

        await fillStay(user)
        expect(await screen.findByText('System price: $320.00')).toBeInTheDocument()
        await user.click(screen.getByRole('button', { name: 'Enter Stay' }))

        await waitFor(() => expect(recordPaperStay).toHaveBeenCalledWith(expect.objectContaining({ paperTotal: null, payment: 'PAID_IN_FULL', amountPaid: null })))
    })

    it('shows the server\'s reason when the stay can\'t be entered', async () => {
        const user = userEvent.setup()
        recordPaperStay.mockRejectedValueOnce({ response: { status: 409, data: 'Room 26 already has a stay on those dates.' } })
        render(<PaperStayPage />)

        await fillStay(user)
        await user.click(screen.getByRole('button', { name: 'Enter Stay' }))

        expect(await screen.findByText('Room 26 already has a stay on those dates.')).toBeInTheDocument()
    })
})
