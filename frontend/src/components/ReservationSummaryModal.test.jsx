import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import ReservationSummaryModal from './ReservationSummaryModal'

const GUEST = { id: 7, firstName: 'Jane', lastName: 'Doe' }
const STAY = { id: 4, guestId: 7, roomId: 3, status: 'CHECKED_IN', channel: 'PHONE', checkInDate: '2027-01-05', checkOutDate: '2027-01-08' }

function renderSummary(context) {
    const handlers = { onRun: vi.fn(), onClose: vi.fn() }
    render(<ReservationSummaryModal reservation={STAY} guest={GUEST} roomLabel="Room 12"
        context={{ role: 'FRONT_DESK', owing: false, reservations: [STAY], ...context }} {...handlers} />)
    return handlers
}

describe('ReservationSummaryModal (Dashboard and Calendar)', () => {
    it('offers the same actions as the Reservations list', () => {
        renderSummary({ owing: true })

        for (const label of ['Collect Payment', 'Check Out', 'Extend Stay', 'Add Extras', 'Move Room', 'Door Code', 'Edit', 'View Folio', 'History']) {
            expect(screen.getByRole('button', { name: label })).toBeInTheDocument()
        }
        expect(screen.getByText('Payment needed')).toBeInTheDocument()
    })

    it('closes and starts the chosen action', async () => {
        const user = userEvent.setup()
        const { onRun, onClose } = renderSummary({ owing: true })

        await user.click(screen.getByRole('button', { name: 'Collect Payment' }))

        expect(onClose).toHaveBeenCalled()
        expect(onRun).toHaveBeenCalledWith('collectPayment', STAY)
    })

    it('has no Payment needed badge or Collect Payment when nothing is owed', () => {
        renderSummary({ owing: false })

        expect(screen.queryByText('Payment needed')).not.toBeInTheDocument()
        expect(screen.queryByRole('button', { name: 'Collect Payment' })).not.toBeInTheDocument()
    })
})
