import { useEffect, useState } from "react"
import { getRooms } from "../api/roomApi"
import { recordPaperStay } from "../api/reservationApi"
import { formatGuestName } from "../utils/guestName"
import GuestStep from "../components/reservation/GuestStep"
import PriceBreakdown from "../components/reservation/PriceBreakdown"
import Stepper from "../components/reservation/Stepper"
import { MAX_GUEST_COUNT } from "../components/reservation/StayDetailsFields"
import { serverMessage, useReservationData, useStayEstimate } from "../components/reservation/useReservationData"

function isoDate(days = 0) {
    const d = new Date()
    d.setDate(d.getDate() + days)
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

const emptyStay = { roomId: '', checkInDate: '', checkOutDate: '', guestCount: 1, paperTotal: '', payment: 'PAID_IN_FULL', amountPaid: '' }

const PAYMENT_OPTIONS = [
    ['PAID_IN_FULL', 'Paid in full', 'They paid the whole stay outside the system (cash, the standalone terminal).'],
    ['PARTIAL', 'Paid part of it', 'Record what they paid; the rest shows as owing and is collected with Collect Payment on the reservation.'],
    ['UNPAID', 'Not paid yet', 'Nothing paid so far; the stay shows as owing and is collected with Collect Payment on the reservation.']
]

// Entering a guest who checked in on paper and is still staying, so the system matches reality.
// The stay goes in checked in to its room, at the price charged on paper, with how much they've
// paid. No card is charged and nothing is sent to the guest.
function PaperStayPage() {
    const { guests, reloadGuests } = useReservationData({ loadExtras: false })
    const [rooms, setRooms] = useState([])
    const [guestId, setGuestId] = useState('')
    const [choosingGuest, setChoosingGuest] = useState(true)
    const [stay, setStay] = useState(emptyStay)
    const [error, setError] = useState(null)
    const [saved, setSaved] = useState(null)
    const [saving, setSaving] = useState(false)

    useEffect(() => {
        getRooms().then(res => setRooms((res.data ?? []).filter(r => r.status !== 'MAINTENANCE').sort((a, b) => a.roomNumber - b.roomNumber)))
    }, [])

    const guest = guests.find(g => g.id === Number(guestId))
    const estimate = useStayEstimate({ checkInDate: stay.checkInDate, checkOutDate: stay.checkOutDate, guestCount: stay.guestCount, guestId })
    const total = stay.paperTotal !== '' ? Number(stay.paperTotal) : estimate?.total

    function update(field, value) {
        setStay(s => ({ ...s, [field]: value }))
    }

    async function handleSubmit(e) {
        e.preventDefault()
        setError(null)
        setSaved(null)

        if (!stay.roomId || !stay.checkInDate || !stay.checkOutDate) {
            setError('Pick the room and both dates.')
            return
        }

        if (stay.payment === 'PARTIAL' && !(Number(stay.amountPaid) > 0)) {
            setError('Enter how much they paid.')
            return
        }

        setSaving(true)
        try {
            const res = await recordPaperStay({
                guestId: Number(guestId),
                roomId: Number(stay.roomId),
                checkInDate: stay.checkInDate,
                checkOutDate: stay.checkOutDate,
                guestCount: stay.guestCount,
                paperTotal: stay.paperTotal === '' ? null : Number(stay.paperTotal),
                payment: stay.payment,
                amountPaid: stay.payment === 'PARTIAL' ? Number(stay.amountPaid) : null
            })
            const room = rooms.find(r => r.id === Number(stay.roomId))
            setSaved({ code: res.data.confirmationCode, guest: formatGuestName(guest), room: room?.roomNumber })
            setStay(emptyStay)
            setGuestId('')
            setChoosingGuest(true)
        } catch (err) {
            setError(serverMessage(err, 'Something went wrong, so nothing was entered. Try again.'))
        }
        setSaving(false)
    }

    return (
        <div>
            <div className="page-header mb-6">
                <h1 className="section-title">Enter a Paper Stay</h1>
            </div>

            <p className="text-sm text-muted mb-6 max-w-2xl">
                For a guest who checked in on paper and is still here. They go in as checked in to their room, at the price you
                charged, with what they've paid so far. No card is charged and nothing is sent to the guest.
            </p>

            {saved && (
                <p className="text-sm text-green mb-6">
                    Entered {saved.guest} in Room {saved.room} (confirmation {saved.code}).
                </p>
            )}

            {choosingGuest ? (
                <div className="feat-card max-w-2xl flex flex-col">
                    <GuestStep
                        guests={guests}
                        reloadGuests={reloadGuests}
                        selectedGuestId={guestId}
                        start="guestList"
                        onChosen={id => { setGuestId(id); setChoosingGuest(false); setSaved(null) }}
                        onExit={guestId ? () => setChoosingGuest(false) : undefined}
                        onCancel={() => setChoosingGuest(!guestId)}
                    />
                </div>
            ) : (
                <form onSubmit={handleSubmit} className="flex flex-col gap-4 max-w-2xl">
                    <div className="flex items-center justify-between gap-3">
                        <p className="text-black font-semibold">{formatGuestName(guest)}</p>
                        <button type="button" onClick={() => setChoosingGuest(true)} className="text-sm font-medium text-green hover:text-black">
                            Change Guest
                        </button>
                    </div>

                    <div className="grid grid-cols-1 md:grid-cols-2 gap-x-6 gap-y-4">
                        <label className="flex flex-col gap-1 text-sm text-muted">
                            Room
                            <select value={stay.roomId} onChange={e => update('roomId', e.target.value)} className="filter-input" required>
                                <option value="">Select a room</option>
                                {rooms.map(room => <option key={room.id} value={room.id}>Room {room.roomNumber}</option>)}
                            </select>
                        </label>

                        <Stepper label="Guests" value={stay.guestCount} min={1} max={MAX_GUEST_COUNT} onChange={n => update('guestCount', n)} />

                        <label className="flex flex-col gap-1 text-sm text-muted">
                            Checked in
                            <input type="date" value={stay.checkInDate} max={isoDate(0)} onChange={e => update('checkInDate', e.target.value)}
                                   className="filter-input" required />
                        </label>

                        <label className="flex flex-col gap-1 text-sm text-muted">
                            Checking out
                            <input type="date" value={stay.checkOutDate} min={isoDate(1)} onChange={e => update('checkOutDate', e.target.value)}
                                   className="filter-input" required />
                        </label>
                    </div>

                    {estimate && (
                        <div className="flex flex-col gap-1">
                            <p className="text-sm text-black">System price: ${estimate.total.toFixed(2)}</p>
                            <PriceBreakdown nights={estimate.nights} />
                        </div>
                    )}

                    <label className="flex flex-col gap-1 text-sm text-muted max-w-xs">
                        Price charged on paper
                        <input type="number" min="0" step="0.01" value={stay.paperTotal} onChange={e => update('paperTotal', e.target.value)}
                               placeholder={estimate ? estimate.total.toFixed(2) : 'Same as the system price'} className="filter-input" />
                        <span className="text-xs">Leave blank to use the system price.</span>
                    </label>

                    <fieldset className="flex flex-col gap-2">
                        <legend className="text-sm text-muted mb-1">What have they paid?</legend>
                        {PAYMENT_OPTIONS.map(([value, label, help]) => (
                            <label key={value} className="filter-input flex items-start gap-2 cursor-pointer">
                                <input type="radio" name="payment" value={value} checked={stay.payment === value}
                                       onChange={() => update('payment', value)} className="mt-1" />
                                <span>
                                    <span className="text-black">{label}</span>
                                    <span className="block text-xs text-muted">{help}</span>
                                </span>
                            </label>
                        ))}
                    </fieldset>

                    {stay.payment === 'PARTIAL' && (
                        <label className="flex flex-col gap-1 text-sm text-muted max-w-xs">
                            Amount paid
                            <input type="number" min="0.01" step="0.01" value={stay.amountPaid} onChange={e => update('amountPaid', e.target.value)}
                                   className="filter-input" required />
                            {total != null && Number(stay.amountPaid) > 0 && (
                                <span className="text-xs">${Math.max(0, total - Number(stay.amountPaid)).toFixed(2)} will show as owing.</span>
                            )}
                        </label>
                    )}

                    {error && <p className="text-sm text-error">{error}</p>}

                    <div className="flex justify-end">
                        <button type="submit" className="btn btn-primary" disabled={saving}>
                            {saving ? 'Entering...' : 'Enter Stay'}
                        </button>
                    </div>
                </form>
            )}
        </div>
    )
}

export default PaperStayPage
