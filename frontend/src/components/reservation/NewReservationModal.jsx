import { useEffect, useState } from "react"
import { differenceInCalendarDays, parseISO } from "date-fns"
import { assignRoom, createMultiRoomReservation, createReservation, getCheckInEstimate, payFullStayNow, payFullStayNowTerminal } from "../../api/reservationApi"
import { getPropertySetting } from "../../api/settingsApi"
import { formatGuestName } from "../../utils/guestName"
import Modal from "../Modal"
import AssignRoomModal from "../AssignRoomModal"
import AcceptJsCardForm from "../AcceptJsCardForm"
import PaymentMethodStep from "../PaymentMethodStep"
import GuestStep from "./GuestStep"
import PriceBreakdown from "./PriceBreakdown"
import BookingExtrasModal from "./BookingExtrasModal"
import PayTimingStep from "./PayTimingStep"
import StayDetailsFields, { RoomLines, RoomTypeSelect } from "./StayDetailsFields"
import { serverMessage, useReservationData, useStayEstimate, useUnavailableRoomTypes } from "./useReservationData"

const NO_ROOM_FOR_DATES = 'No room of this type is available for the selected dates.'

function isToday(dateString) {
    const now = new Date()
    const todayString = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
    return dateString === todayString
}

// Booking a stay: pick the guest, describe the stay, then (for phone bookings and future
// walk-ins) optionally pick a room and choose when to pay. A walk-in arriving today is created
// straight away and paid at check-in.
function NewReservationModal({ onSaved, onClose }) {
    const { roomTypes, guests, reloadGuests, multiRoomBookingEnabled, extras } = useReservationData({ loadExtras: true })

    const [step, setStep] = useState('guest')
    const [form, setForm] = useState({ guestId: '', roomTypeId: '', adults: 1, children: 0, checkInDate: '', checkOutDate: '', channel: null })
    const [roomLines, setRoomLines] = useState([{ roomTypeId: '', quantity: 1 }])
    const [stagedExtras, setStagedExtras] = useState([])
    const [showExtras, setShowExtras] = useState(false)
    const [dateLeftInset, setDateLeftInset] = useState(0)
    const [error, setError] = useState(null)

    const [provider, setProvider] = useState(null)
    const [pendingForm, setPendingForm] = useState(null)
    const [selectedRoomId, setSelectedRoomId] = useState('')
    const [payNowReservation, setPayNowReservation] = useState(null)
    const [payNowAmount, setPayNowAmount] = useState(null)

    useEffect(() => {
        getPropertySetting('payment_provider').then(res => setProvider(res.data.value))
    }, [])

    const paymentReady = provider === 'authorizenet'
    const guest = guests.find(g => g.id === Number(form.guestId))
    const guestCount = form.adults + form.children
    const extraSelections = stagedExtras.map(item => ({ extraId: item.extraId, quantity: item.quantity }))
    const unavailableRoomTypeIds = useUnavailableRoomTypes(form.checkInDate, form.checkOutDate)
    const estimate = useStayEstimate({ checkInDate: form.checkInDate, checkOutDate: form.checkOutDate, guestCount, guestId: form.guestId, extraSelections })
    const isFutureWalkIn = form.channel === 'WALK_IN' && form.checkInDate
        ? differenceInCalendarDays(parseISO(form.checkInDate), new Date()) > 0
        : false
    const isDirty = Boolean(form.guestId || form.roomTypeId || form.checkInDate || form.channel || stagedExtras.length)

    function isMultiRoom(lines) {
        return lines.length > 1 || lines.some(l => Number(l.quantity) > 1)
    }

    function updateRoomLine(index, field, value) {
        setRoomLines(lines => lines.map((line, i) => i === index ? { ...line, [field]: value } : line))
    }

    function bookingError(err) {
        return err.response?.status === 400 ? serverMessage(err, NO_ROOM_FOR_DATES) : serverMessage(err, 'Something went wrong.')
    }

    async function handleSubmit(e) {
        e.preventDefault()
        setError(null)

        if (!form.guestId) {
            setError('Please select a guest.')
            return
        }

        if (!multiRoomBookingEnabled) {
            if (!form.roomTypeId) {
                setError('Please select a room type.')
                return
            }
        } else if (roomLines.some(l => !l.roomTypeId)) {
            setError('Please select a room type for each room.')
            return
        }

        if (unavailableRoomTypeIds.includes(Number(form.roomTypeId))) {
            setError(NO_ROOM_FOR_DATES)
            return
        }

        if (form.checkOutDate <= form.checkInDate) {
            setError('Check-out date must be after check-in date.')
            return
        }

        if (!form.channel) {
            setError('Please select how this reservation is being booked.')
            return
        }

        const walkInToday = form.channel === 'WALK_IN' && isToday(form.checkInDate)
        const basePayload = {
            guestId: form.guestId,
            checkInDate: form.checkInDate,
            checkOutDate: form.checkOutDate,
            guestCount,
            channel: form.channel
        }

        // Multi-room booking is feature-flagged off by default (not yet integrated with the
        // assign-room/pay-timing flow below). While disabled, roomLines never grows past one line.
        if (multiRoomBookingEnabled && isMultiRoom(roomLines)) {
            const payload = { ...basePayload, rooms: roomLines.map(l => ({ roomTypeId: Number(l.roomTypeId), quantity: Number(l.quantity) })) }

            if (walkInToday) {
                try {
                    await createMultiRoomReservation({ ...payload, roomPaymentMethodId: null, extras: extraSelections })
                    onSaved()
                } catch (err) {
                    setError(bookingError(err))
                }
                return
            }

            if (!paymentReady) {
                setError('Payment provider is not connected. Check Settings.')
                return
            }
            setPendingForm({ ...payload, multiRoom: true })
            setStep('payment')
            return
        }

        const payload = { ...basePayload, roomTypeId: Number(form.roomTypeId) }

        if (walkInToday) {
            try {
                const res = await createReservation({ ...payload, roomPaymentMethodId: null, extras: extraSelections })
                onSaved(res.data.id)
            } catch (err) {
                setError(bookingError(err))
            }
            return
        }

        // A future-dated walk-in or any phone booking has no guest present yet, so staff can
        // optionally lock in a specific room before choosing when to pay.
        setPendingForm({ ...payload, multiRoom: false })
        setSelectedRoomId('')
        setStep('assign-room')
    }

    // The room (if any) was picked before the reservation existed; assign it now that it does. A
    // failure here (someone else just took it) doesn't block finishing: the reservation is secured
    // either way, and the room can still be assigned later.
    async function completeReservation(created) {
        if (selectedRoomId) {
            try {
                await assignRoom(created.id, Number(selectedRoomId))
            } catch (err) {
                console.error('Failed to assign room:', err)
            }
        }
        onSaved()
    }

    async function handleCapture(paymentMethodId) {
        try {
            const { multiRoom, ...payload } = pendingForm
            if (multiRoom) {
                await createMultiRoomReservation({ ...payload, roomPaymentMethodId: paymentMethodId, extras: extraSelections })
                onSaved()
            } else {
                const res = await createReservation({ ...payload, roomPaymentMethodId: paymentMethodId, extras: extraSelections })
                completeReservation(res.data)
            }
        } catch (err) {
            setStep('form')
            setError(bookingError(err))
        }
    }

    async function handlePayNow() {
        if (form.channel === 'WALK_IN') {
            try {
                const res = await createReservation({ ...pendingForm, roomPaymentMethodId: null, extras: extraSelections })
                setPayNowReservation(res.data)
                const estimateRes = await getCheckInEstimate(res.data.id)
                setPayNowAmount(estimateRes.data.total)
                setStep('pay-now')
            } catch (err) {
                setStep('form')
                setError(bookingError(err))
            }
            return
        }

        // A phone booking paying now gives its card over the phone before the reservation is made.
        if (!paymentReady) {
            setStep('form')
            setError('Payment provider is not connected. Check Settings.')
            return
        }
        setStep('payment')
    }

    async function handlePayLater() {
        try {
            // Nothing is charged now; the stay is collected on the terminal at check-in.
            const res = await createReservation({ ...pendingForm, roomPaymentMethodId: null, extras: extraSelections })
            completeReservation(res.data)
        } catch (err) {
            setStep('form')
            setError(bookingError(err))
        }
    }

    // A separate modal rather than a step inside this one: picking a room (or skipping) hands
    // control back for the pay-timing choice.
    if (step === 'assign-room') {
        return (
            <AssignRoomModal
                roomTypeId={form.roomTypeId}
                checkInDate={form.checkInDate}
                checkOutDate={form.checkOutDate}
                onSaved={roomId => { setSelectedRoomId(String(roomId)); setStep('pay-timing') }}
                onClose={() => { setSelectedRoomId(''); setStep('pay-timing') }}
                onBack={() => setStep('form')}
            />
        )
    }

    // Shown in place of the booking, like Change Room in Edit, so Escape only closes this.
    if (showExtras) {
        return (
            <BookingExtrasModal
                extras={extras}
                checkInDate={form.checkInDate}
                checkOutDate={form.checkOutDate}
                staged={stagedExtras}
                onChoose={items => { setStagedExtras(items); setShowExtras(false) }}
                onClose={() => setShowExtras(false)}
            />
        )
    }

    return (
        <Modal onClose={onClose} size="reservation" scrollable padded={false} isDirty={isDirty}>
            {step === 'guest' && (
                <GuestStep
                    guests={guests}
                    reloadGuests={reloadGuests}
                    selectedGuestId={form.guestId}
                    start="guestList"
                    onChosen={guestId => { setForm(f => ({ ...f, guestId })); setStep('form') }}
                    onExit={form.guestId ? () => setStep('form') : undefined}
                    onCancel={onClose}
                />
            )}

            {step === 'form' && (
                <>
                    <h2 className="text-lg text-black font-semibold px-6 pt-6 pb-4">New Reservation for {formatGuestName(guest)}</h2>
                    <form onSubmit={handleSubmit} className="flex flex-col flex-1 min-h-0">
                        <div className="flex flex-col gap-2 overflow-y-auto px-6 pb-4 flex-1 min-h-0">
                            <StayDetailsFields
                                form={form}
                                setForm={setForm}
                                leading={(
                                    <div>
                                        <label className="block text-sm text-muted mb-1">How is this being booked?</label>
                                        <div className="flex justify-left gap-2">
                                            <button type="button" onClick={() => setForm(f => ({ ...f, channel: 'PHONE' }))} className={`filter-btn${form.channel === 'PHONE' ? ' active' : ''}`}>Phone</button>
                                            <button type="button" onClick={() => setForm(f => ({ ...f, channel: 'WALK_IN' }))} className={`filter-btn${form.channel === 'WALK_IN' ? ' active' : ''}`}>Walk-In</button>
                                        </div>
                                    </div>
                                )}
                                roomTypeLabelText={multiRoomBookingEnabled ? 'Rooms' : 'Room Type'}
                                roomTypeControl={multiRoomBookingEnabled ? (
                                    <RoomLines
                                        roomLines={roomLines}
                                        roomTypes={roomTypes}
                                        onUpdate={updateRoomLine}
                                        onAdd={() => setRoomLines(lines => [...lines, { roomTypeId: '', quantity: 1 }])}
                                        onRemove={index => setRoomLines(lines => lines.filter((_, i) => i !== index))}
                                    />
                                ) : (
                                    <RoomTypeSelect
                                        value={form.roomTypeId}
                                        onChange={e => setForm(f => ({ ...f, roomTypeId: e.target.value }))}
                                        roomTypes={roomTypes}
                                        unavailableRoomTypeIds={unavailableRoomTypeIds}
                                    />
                                )}
                                dateLeftInset={dateLeftInset}
                                onDateLeftInsetChange={setDateLeftInset}
                                guest={guest}
                                showGuestNotes
                            >
                                <div className="flex flex-col gap-1">
                                    <button type="button" onClick={() => setShowExtras(true)} className="text-sm font-medium text-green hover:text-black self-start">
                                        {stagedExtras.length ? 'Change Extras' : 'Add Extras'}
                                    </button>
                                    {stagedExtras.length > 0 && (
                                        <p className="text-sm text-black">
                                            {stagedExtras.map(item => `${item.name}${item.quantity > 1 ? ` x${item.quantity}` : ''}`).join(', ')}
                                        </p>
                                    )}
                                </div>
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
                                    <button type="submit" className="btn btn-primary">Continue</button>
                                </div>
                            </div>
                        </div>
                    </form>
                </>
            )}

            {step === 'pay-timing' && (
                <PayTimingStep
                    checkInDate={form.checkInDate}
                    isFutureWalkIn={isFutureWalkIn}
                    onPayNow={handlePayNow}
                    onPayLater={handlePayLater}
                    onBack={() => setStep('assign-room')}
                />
            )}

            {step === 'payment' && (
                <>
                    <h2 className="text-lg text-black font-semibold px-6 pt-6 pb-4">Card Details</h2>
                    <div className="px-6 pb-6 overflow-y-auto">
                        <AcceptJsCardForm onCapture={handleCapture} onCancel={() => setStep('pay-timing')} submitLabel="Confirm & Reserve" amount={estimate?.total} label="Estimated Total" />
                    </div>
                </>
            )}

            {step === 'pay-now' && (
                <>
                    <h2 className="text-lg text-black font-semibold px-6 pt-6 pb-4">Charge for Stay</h2>
                    <div className="px-6 pb-6 overflow-y-auto">
                        <PaymentMethodStep
                            amount={payNowAmount}
                            amountLabel="Total Charge"
                            description="Charge the full stay for this booking now. Room assignment and the door code still happen when the guest actually arrives."
                            dual={false}
                            submitLabel="Charge"
                            onSubmitToken={async roomToken => {
                                await payFullStayNow(payNowReservation.id, roomToken)
                                completeReservation(payNowReservation)
                            }}
                            onSubmitTerminal={async deviceId => {
                                await payFullStayNowTerminal(payNowReservation.id, deviceId)
                                completeReservation(payNowReservation)
                            }}
                            onCancel={() => completeReservation(payNowReservation)}
                            terminalErrorMessage="Failed to charge card. It may have been declined on the terminal."
                            recordOnlyErrorMessage="Failed to charge card."
                        />
                    </div>
                </>
            )}
        </Modal>
    )
}

export default NewReservationModal
