import { useEffect, useState } from "react"
import { shortenStay, updateReservation } from "../../api/reservationApi"
import { getRoom } from "../../api/roomApi"
import { addFolioItem, getFolioByReservationId } from "../../api/folioApi"
import { formatGuestName } from "../../utils/guestName"
import Modal from "../Modal"
import MoveRoomModal from "../MoveRoomModal"
import GuestStep from "./GuestStep"
import PriceBreakdown from "./PriceBreakdown"
import ManagerApprovalPrompt from "./ManagerApprovalPrompt"
import ExtrasPicker from "./ExtrasPicker"
import StayDetailsFields, { roomTypeLabel } from "./StayDetailsFields"
import { serverMessage, useReservationData, useStayEstimate } from "./useReservationData"

function nights(checkInDate, checkOutDate) {
    return Math.round((new Date(`${checkOutDate}T00:00:00`) - new Date(`${checkInDate}T00:00:00`)) / 86400000)
}

function initialForm(reservation) {
    return {
        guestId: reservation.guestId ?? '',
        roomTypeId: reservation.roomTypeId ?? '',
        adults: reservation.guestCount ?? 1,
        children: 0,
        checkInDate: reservation.checkInDate ?? '',
        checkOutDate: reservation.checkOutDate ?? ''
    }
}

// Editing a booked or checked-in stay: the guest, guest count and dates. Status changes have their
// own actions (check in, check out, cancel), the room is changed with Change Room, and the server
// works out the price. Only the stay's facts are sent.
function EditReservationModal({ reservation, onSaved, onClose }) {
    const checkedIn = reservation.status === 'CHECKED_IN'
    const { roomTypes, guests, reloadGuests, extras } = useReservationData({ loadExtras: checkedIn })

    const [step, setStep] = useState('form')
    const [initial] = useState(() => initialForm(reservation))
    const [form, setForm] = useState(initial)
    const [assignedRoom, setAssignedRoom] = useState(null)
    const [folioId, setFolioId] = useState(null)
    const [showExtras, setShowExtras] = useState(false)
    const [dateLeftInset, setDateLeftInset] = useState(0)
    const [error, setError] = useState(null)
    const [saving, setSaving] = useState(false)
    const [approvalReason, setApprovalReason] = useState(null)

    useEffect(() => {
        if (reservation.roomId != null) {
            getRoom(reservation.roomId).then(res => setAssignedRoom(res.data)).catch(() => setAssignedRoom(null))
        }
        if (checkedIn) {
            getFolioByReservationId(reservation.id).then(res => setFolioId(res.data.id))
        }
    }, [reservation.id, reservation.roomId, checkedIn])

    const guest = guests.find(g => g.id === Number(form.guestId))
    const guestCount = form.adults + form.children
    const isDirty = JSON.stringify(form) !== JSON.stringify(initial)
    const estimate = useStayEstimate({ checkInDate: form.checkInDate, checkOutDate: form.checkOutDate, guestCount, guestId: form.guestId })

    async function addExtraNow(extra, quantity) {
        if (!folioId) return null
        try {
            await addFolioItem(folioId, extra.id, quantity)
            return 'Added.'
        } catch (err) {
            return err.response?.status === 409 ? 'Folio is closed.' : 'Failed to add item.'
        }
    }

    async function handleSubmit(e) {
        e.preventDefault()
        setError(null)

        if (!form.guestId) {
            setError('Please select a guest.')
            return
        }

        if (form.checkOutDate <= form.checkInDate) {
            setError('Check-out date must be after check-in date.')
            return
        }

        if (checkedIn && form.checkInDate !== reservation.checkInDate) {
            setError("A checked-in guest's check-in date can't change.")
            return
        }

        setSaving(true)
        try {
            await updateReservation(reservation.id, stayFacts())
            onSaved()
        } catch (err) {
            if (err.response?.status === 428) {
                // Allowed, but only with a manager: ask for one and try again.
                setApprovalReason(serverMessage(err, "This change needs a manager's approval."))
                setStep('approval')
            } else {
                setError(serverMessage(err, err.response?.status === 400
                    ? 'No room of this type is available for the selected dates.'
                    : 'Something went wrong.'))
            }
        }
        setSaving(false)
    }

    function stayFacts(approval = {}) {
        return {
            guestId: Number(form.guestId),
            roomTypeId: Number(form.roomTypeId),
            checkInDate: form.checkInDate,
            checkOutDate: form.checkOutDate,
            guestCount,
            // Not editable here, so it goes back unchanged rather than being cleared.
            specialRequests: reservation.specialRequests ?? null,
            ...approval
        }
    }

    // A shorter stay (same check-in) goes through Shorten, which refunds the removed nights; any
    // other changes are then saved under the same approval. Anything else is re-sent with it.
    async function handleApprove(approverUsername, approverPin) {
        const shortening = form.checkInDate === initial.checkInDate
            && nights(form.checkInDate, form.checkOutDate) < nights(initial.checkInDate, initial.checkOutDate)

        if (shortening) {
            await shortenStay(reservation.id, form.checkOutDate, approverUsername, approverPin)
            const otherChanges = form.guestId !== initial.guestId || form.adults !== initial.adults || form.children !== initial.children
            if (otherChanges) {
                await updateReservation(reservation.id, stayFacts({ approverUsername, approverPin }))
            }
        } else {
            await updateReservation(reservation.id, stayFacts({ approverUsername, approverPin }))
        }

        onSaved()
    }

    // Change Room is its own action, not part of this form's save: it closes the edit on success
    // so the list refetches, like Move/Assign Room elsewhere.
    if (step === 'change-room') {
        return <MoveRoomModal reservation={reservation} onSaved={onSaved} onClose={() => setStep('form')} />
    }

    const roomType = roomTypes.find(rt => rt.id === Number(form.roomTypeId))

    return (
        <Modal onClose={onClose} size="reservation" scrollable padded={false} isDirty={isDirty}>
            {step === 'guest' && (
                <GuestStep
                    guests={guests}
                    reloadGuests={reloadGuests}
                    selectedGuestId={form.guestId}
                    start="guestList"
                    onChosen={guestId => { setForm(f => ({ ...f, guestId })); setStep('form') }}
                    onExit={() => setStep('form')}
                    onCancel={onClose}
                />
            )}

            {step === 'approval' && (
                <ManagerApprovalPrompt
                    reason={approvalReason}
                    onApprove={handleApprove}
                    onCancel={() => setStep('form')}
                />
            )}

            {step === 'form' && (
                <>
                    <h2 className="text-lg text-black font-semibold px-6 pt-6 pb-4">Edit Reservation for {formatGuestName(guest)}</h2>
                    <form onSubmit={handleSubmit} className="flex flex-col flex-1 min-h-0">
                        <div className="flex flex-col gap-2 overflow-y-auto px-6 pb-4 flex-1 min-h-0">
                            <StayDetailsFields
                                form={form}
                                setForm={setForm}
                                excludeReservationId={reservation.id}
                                roomTypeControl={(
                                    <div className="flex flex-col gap-1">
                                        <p className="text-sm text-black">
                                            {roomType ? roomTypeLabel(roomType) : '—'}
                                            {assignedRoom && ` — Room ${assignedRoom.roomNumber}`}
                                        </p>
                                        <button type="button" onClick={() => setStep('change-room')} className="text-sm font-medium text-green hover:text-black self-start">
                                            Change Room
                                        </button>
                                    </div>
                                )}
                                dateLeftInset={dateLeftInset}
                                onDateLeftInsetChange={setDateLeftInset}
                                guest={guest}
                                showGuestNotes
                            >
                                {checkedIn && (
                                    <div className="flex justify-end" style={{ paddingRight: dateLeftInset }}>
                                        <button type="button" onClick={() => setShowExtras(!showExtras)} className="btn btn-secondary !py-2 !px-3 !text-sm">
                                            {showExtras ? 'Hide Extras' : 'Add Extras'}
                                        </button>
                                    </div>
                                )}

                                {checkedIn && showExtras && <ExtrasPicker extras={extras} onAddNow={addExtraNow} />}
                            </StayDetailsFields>
                        </div>

                        <div className="flex flex-col gap-3 px-6 py-4 border-t border-tan flex-shrink-0">
                            {estimate && <p className="text-sm text-black font-medium">Grand Total: ${estimate.total.toFixed(2)}</p>}
                            {estimate && <PriceBreakdown nights={estimate.nights} />}

                            {error && <p className="text-sm text-error">{error}</p>}

                            <div className="flex justify-between gap-3">
                                <button type="button" onClick={() => setStep('guest')} className="btn btn-secondary">
                                    Change Guest
                                </button>
                                <div className="flex gap-3">
                                    <button type="button" onClick={onClose} className="btn btn-secondary">Cancel</button>
                                    <button type="submit" className="btn btn-primary" disabled={!isDirty || saving}>
                                        {saving ? 'Saving...' : 'Save'}
                                    </button>
                                </div>
                            </div>
                        </div>
                    </form>
                </>
            )}
        </Modal>
    )
}

export default EditReservationModal
