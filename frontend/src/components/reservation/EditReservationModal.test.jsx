import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import EditReservationModal from './EditReservationModal'

vi.mock('../../api/reservationApi', () => ({
    updateReservation: vi.fn(),
    getReservationEstimateWithExtras: vi.fn()
}))
vi.mock('../../api/roomTypeApi', () => ({ getRoomTypes: vi.fn(), getUnavailableRoomTypeIds: vi.fn() }))
vi.mock('../../api/roomApi', () => ({ getRoom: vi.fn(), getAvailableRooms: vi.fn() }))
vi.mock('../../api/guestApi', () => ({ createGuest: vi.fn(), getGuests: vi.fn(), updateGuest: vi.fn(), setGuestNotes: vi.fn() }))
vi.mock('../../api/folioApi', () => ({ getFolioByReservationId: vi.fn(), addFolioItem: vi.fn() }))
vi.mock('../../api/featureFlagsApi', () => ({ getFeatureFlags: vi.fn() }))
vi.mock('../../api/extrasApi', () => ({ getExtras: vi.fn() }))
vi.mock('../MoveRoomModal', () => ({ default: () => <div>Move Room dialog</div> }))
// Lets a test pick new dates without driving the real calendar.
let pickRange = null
vi.mock('../ReservationDatePicker', () => ({
    default: ({ onRangeSelected }) => (
        <button type="button" onClick={() => onRangeSelected(pickRange)}>Pick dates</button>
    )
}))

import { updateReservation, getReservationEstimateWithExtras } from '../../api/reservationApi'
import { getRoomTypes } from '../../api/roomTypeApi'
import { getRoom } from '../../api/roomApi'
import { getGuests } from '../../api/guestApi'
import { getFeatureFlags } from '../../api/featureFlagsApi'
import { getFolioByReservationId } from '../../api/folioApi'
import { getExtras } from '../../api/extrasApi'

const GUEST = { id: 7, firstName: 'Jane', lastName: 'Doe', phoneNumber: '5551234567', flagged: false }
const BOOKED = {
    id: 1, guestId: 7, roomId: null, roomTypeId: 2, checkInDate: '2026-07-10', checkOutDate: '2026-07-13',
    status: 'CONFIRMED', channel: 'PHONE', guestCount: 1, rateType: 'NIGHTLY', specialRequests: 'Ground floor please'
}

describe('EditReservationModal', () => {
    beforeEach(() => {
        vi.clearAllMocks()
        getRoomTypes.mockResolvedValue({ data: [{ id: 2, name: 'Double Full' }] })
        getGuests.mockResolvedValue({ data: [GUEST] })
        getFeatureFlags.mockResolvedValue({ data: { multiRoomBookingEnabled: false } })
        getReservationEstimateWithExtras.mockResolvedValue({ data: { total: 240 } })
        getRoom.mockResolvedValue({ data: { roomNumber: 12 } })
        getFolioByReservationId.mockResolvedValue({ data: { id: 9 } })
        getExtras.mockResolvedValue({ data: [] })
        updateReservation.mockResolvedValue({ data: {} })
        pickRange = { checkInDate: '2026-07-10', checkOutDate: '2026-07-14' }
    })

    it('sends only the stay\'s facts, keeping special requests', async () => {
        const user = userEvent.setup()
        const onSaved = vi.fn()
        render(<EditReservationModal reservation={BOOKED} onSaved={onSaved} onClose={vi.fn()} />)

        await user.click(await screen.findByRole('button', { name: 'Pick dates' }))
        await user.click(screen.getByRole('button', { name: 'Increase Adults' }))
        await user.click(screen.getByRole('button', { name: 'Save' }))

        await waitFor(() => expect(updateReservation).toHaveBeenCalledTimes(1))
        expect(updateReservation).toHaveBeenCalledWith(1, {
            guestId: 7, roomTypeId: 2, checkInDate: '2026-07-10', checkOutDate: '2026-07-14', guestCount: 2,
            specialRequests: 'Ground floor please'
        })
        expect(onSaved).toHaveBeenCalled()
    })

    it('has no status control; cancelling is its own action', async () => {
        render(<EditReservationModal reservation={BOOKED} onSaved={vi.fn()} onClose={vi.fn()} />)

        await screen.findByRole('button', { name: 'Save' })
        expect(screen.queryByText('Status')).not.toBeInTheDocument()
        expect(screen.queryByRole('option', { name: 'Cancelled' })).not.toBeInTheDocument()
    })

    it('keeps Save disabled until something changes', async () => {
        render(<EditReservationModal reservation={BOOKED} onSaved={vi.fn()} onClose={vi.fn()} />)

        expect(await screen.findByRole('button', { name: 'Save' })).toBeDisabled()
    })

    it('shows the server\'s reason when an edit is refused', async () => {
        const user = userEvent.setup()
        updateReservation.mockRejectedValue({ response: { status: 409, data: 'Folio is closed.' } })
        render(<EditReservationModal reservation={BOOKED} onSaved={vi.fn()} onClose={vi.fn()} />)

        await user.click(await screen.findByRole('button', { name: 'Pick dates' }))
        await user.click(screen.getByRole('button', { name: 'Save' }))

        expect(await screen.findByText('Folio is closed.')).toBeInTheDocument()
    })

    it("won't move a checked-in guest's check-in date", async () => {
        const user = userEvent.setup()
        pickRange = { checkInDate: '2026-07-11', checkOutDate: '2026-07-14' }
        render(<EditReservationModal reservation={{ ...BOOKED, status: 'CHECKED_IN', roomId: 3 }} onSaved={vi.fn()} onClose={vi.fn()} />)

        await user.click(await screen.findByRole('button', { name: 'Pick dates' }))
        await user.click(screen.getByRole('button', { name: 'Save' }))

        expect(await screen.findByText("A checked-in guest's check-in date can't change.")).toBeInTheDocument()
        expect(updateReservation).not.toHaveBeenCalled()
    })

    it('shows the assigned room and opens Change Room', async () => {
        const user = userEvent.setup()
        render(<EditReservationModal reservation={{ ...BOOKED, roomId: 3 }} onSaved={vi.fn()} onClose={vi.fn()} />)

        expect(await screen.findByText(/Room 12/)).toBeInTheDocument()
        await user.click(screen.getByRole('button', { name: 'Change Room' }))
        expect(await screen.findByText('Move Room dialog')).toBeInTheDocument()
    })
})
