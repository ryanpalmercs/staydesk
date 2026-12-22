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
    it('confirms a returning guest and hands back their id', async () => {
        const user = userEvent.setup()
        const { onChosen } = renderStep()

        await user.click(screen.getByRole('button', { name: 'Returning Guest' }))
        await user.click(screen.getByText('JANE DOE'))
        await user.click(screen.getByRole('button', { name: 'Continue' }))

        expect(onChosen).toHaveBeenCalledWith(7)
    })

    it('goes back from the guest list to the new/returning choice', async () => {
        const user = userEvent.setup()
        const { onExit } = renderStep()

        await user.click(screen.getByRole('button', { name: 'Returning Guest' }))
        await user.click(screen.getByRole('button', { name: 'Back' }))

        expect(screen.getByText('New or Returning Guest?')).toBeInTheDocument()
        expect(onExit).not.toHaveBeenCalled()
    })

    it('leaves the picker when Back is pressed on the list it started on (Change Guest)', async () => {
        const user = userEvent.setup()
        const { onExit } = renderStep({ start: 'guestList' })

        await user.click(screen.getByRole('button', { name: 'Back' }))

        expect(onExit).toHaveBeenCalled()
    })

    it('returns from New Guest to the list it was opened from', async () => {
        const user = userEvent.setup()
        renderStep({ start: 'guestList' })

        await user.click(screen.getByRole('button', { name: 'New Guest' }))
        await user.click(screen.getByRole('button', { name: 'Back' }))

        expect(screen.getByText('Select Guest')).toBeInTheDocument()
    })
})
