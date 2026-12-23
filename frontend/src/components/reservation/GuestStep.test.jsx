import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import GuestStep from './GuestStep'

vi.mock('../../api/guestApi', () => ({ createGuest: vi.fn(), setGuestNotes: vi.fn(), updateGuest: vi.fn() }))

const GUESTS = [{ id: 7, firstName: 'Jane', lastName: 'Doe', phoneNumber: '5551234567', flagged: false }]

function renderStep(props = {}) {
    const handlers = { onChosen: vi.fn(), onExit: vi.fn(), onCancel: vi.fn() }
    render(<GuestStep guests={GUESTS} reloadGuests={vi.fn()} {...handlers} {...props} />)
    return handlers
}

describe('GuestStep', () => {
    it('opens on the guest list, since most guests are returning', async () => {
        const user = userEvent.setup()
        const { onChosen } = renderStep()

        expect(screen.getByText('Select Guest')).toBeInTheDocument()
        await user.click(screen.getByText('JANE DOE'))
        await user.click(screen.getByRole('button', { name: 'Continue' }))

        expect(onChosen).toHaveBeenCalledWith(7)
    })

    it('adds a guest who isn\'t on the list from the New Guest button', async () => {
        const user = userEvent.setup()
        renderStep()

        await user.click(screen.getByRole('button', { name: 'New Guest' }))

        expect(screen.getByPlaceholderText('First name')).toBeInTheDocument()
    })

    it('leaves the picker when Back is pressed on the list (Change Guest)', async () => {
        const user = userEvent.setup()
        const { onExit } = renderStep()

        await user.click(screen.getByRole('button', { name: 'Back' }))

        expect(onExit).toHaveBeenCalled()
    })

    it('offers no Back on the list when there\'s nothing to go back to (a new booking)', () => {
        renderStep({ onExit: undefined })

        expect(screen.queryByRole('button', { name: 'Back' })).not.toBeInTheDocument()
        expect(screen.getByRole('button', { name: 'Cancel' })).toBeInTheDocument()
    })

    it('returns from New Guest to the list', async () => {
        const user = userEvent.setup()
        renderStep()

        await user.click(screen.getByRole('button', { name: 'New Guest' }))
        await user.click(screen.getByRole('button', { name: 'Back' }))

        expect(screen.getByText('Select Guest')).toBeInTheDocument()
    })
})
