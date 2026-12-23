import { useState } from "react"
import { cancelReservation, checkIn, checkInTerminal, checkOut, deleteReservation } from "../../api/reservationApi"
import { getFolioByReservationId } from "../../api/folioApi"
import { formatGuestName } from "../../utils/guestName"
import AddExtrasModal from "../AddExtrasModal"
import AssignRoomModal from "../AssignRoomModal"
import CheckInPaymentModal from "../CheckInPaymentModal"
import CollectPaymentModal from "../CollectPaymentModal"
import ConfirmDialog from "../ConfirmDialog"
import DeleteReservationModal from "../DeleteReservationModal"
import DoorCodeModal from "../DoorCodeModal"
import ExtendStayModal from "../ExtendStayModal"
import FolioModal from "../FolioModal"
import MoveRoomModal from "../MoveRoomModal"
import EditReservationModal from "../reservation/EditReservationModal"
import ReservationHistoryModal from "../reservation/ReservationHistoryModal"

// Carries out a reservation action (see reservationActions.js) and shows its pop-up, the same way
// on every screen (#532). `run(key, reservation)` starts one; `element` is the open pop-up, which
// the screen renders; `error` is a failed action's message. `onChanged` is called after anything
// that changes reservations, so the screen reloads its own data.
export default function useReservationActionRunner({ reservations, guestsMap, roomsMap, onChanged }) {
    const [open, setOpen] = useState(null)
    const [error, setError] = useState(null)

    const close = () => setOpen(null)
    const guestNameOf = r => guestsMap[r.guestId] ? formatGuestName(guestsMap[r.guestId]) : null
    const roomNumberById = Object.fromEntries(Object.values(roomsMap).map(room => [room.id, room.roomNumber]))

    async function showFolio(reservation) {
        const folio = await getFolioByReservationId(reservation.id)
        setOpen({ key: 'folio', reservation, folioId: folio.data.id })
    }

    async function run(key, reservation) {
        setError(null)

        if (key === 'checkOut') {
            try {
                await checkOut(reservation.id)
                onChanged()
                await showFolio(reservation)
            } catch (err) {
                setError(err.response?.status === 409 ? 'Guest is already checked out.' : 'Something went wrong checking out.')
            }
            return
        }

        if (key === 'viewFolio') {
            try {
                await showFolio(reservation)
            } catch {
                setError('Failed to load folio.')
            }
            return
        }

        setOpen({ key, reservation })
    }

    // Saved, so close and reload. Check-in keeps its pop-up open to show the result.
    function saved() {
        close()
        onChanged()
    }

    function render() {
        if (!open) return null
        const r = open.reservation

        switch (open.key) {
            case 'checkIn': {
                // A new walk-in is checked in straight after booking, by ID: wait for the list to have it.
                const current = reservations.find(x => x.id === r.id)
                if (!current) return null
                return (
                    <CheckInPaymentModal
                        reservationId={r.id}
                        reservation={current}
                        onConfirm={async (roomId, incidentalsPaymentMethodId, roomPaymentMethodId) => {
                            const res = await checkIn(r.id, roomId, incidentalsPaymentMethodId, roomPaymentMethodId)
                            onChanged()
                            return res.data.doorAccessStatus
                        }}
                        onConfirmTerminal={async (roomId, posDeviceId) => {
                            const res = await checkInTerminal(r.id, roomId, posDeviceId)
                            onChanged()
                            return res.data.doorAccessStatus
                        }}
                        onClose={close}
                    />
                )
            }
            case 'collectPayment':
                return <CollectPaymentModal reservation={r} guestName={guestNameOf(r)} onSaved={saved} onClose={close} />
            case 'assignRoom':
                return (
                    <AssignRoomModal
                        roomTypeId={r.roomTypeId}
                        checkInDate={r.checkInDate}
                        checkOutDate={r.checkOutDate}
                        reservationId={r.id}
                        onSaved={saved}
                        onClose={close}
                    />
                )
            case 'extendStay':
                return <ExtendStayModal reservation={r} onSaved={saved} onClose={close} />
            case 'addExtras':
                return <AddExtrasModal reservation={r} guestName={guestNameOf(r)} onClose={added => { close(); if (added) onChanged() }} />
            case 'moveRoom':
                return <MoveRoomModal reservation={r} onSaved={saved} onClose={close} />
            case 'doorCode':
                return <DoorCodeModal reservationId={r.id} roomNumber={roomsMap[r.roomId]?.roomNumber ?? '—'} onClose={close} />
            case 'edit':
                return <EditReservationModal reservation={r} onSaved={saved} onClose={close} />
            case 'cancel':
                return (
                    <ConfirmDialog
                        message="Cancel this reservation? It will be marked as cancelled."
                        cancelLabel="Nevermind"
                        confirmLabel="Yes, Cancel"
                        onCancel={close}
                        onConfirm={async () => {
                            close()
                            try {
                                await cancelReservation(r.id)
                                onChanged()
                            } catch (err) {
                                setError(err.response?.status === 409 ? 'Guest is already checked in.' : 'Something went wrong cancelling.')
                            }
                        }}
                    />
                )
            case 'folio':
                return <FolioModal folioId={open.folioId} reservationId={r.id} onClose={close} onPaid={onChanged} />
            case 'history':
                return <ReservationHistoryModal reservationId={r.id} roomNumberById={roomNumberById} onClose={close} />
            case 'delete':
                return (
                    <DeleteReservationModal
                        guest={guestsMap[r.guestId]}
                        onConfirm={async () => {
                            await deleteReservation(r.id)
                            onChanged()
                        }}
                        onClose={close}
                    />
                )
            default:
                return null
        }
    }

    return { run, element: render(), error, clearError: () => setError(null) }
}
