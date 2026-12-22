import { Trash2 } from "lucide-react"
import ReservationDatePicker from "../ReservationDatePicker"
import Stepper from "./Stepper"

export const MAX_GUEST_COUNT = 4

function sortedRoomTypes(roomTypes) {
    return [...roomTypes].sort((a, b) => a.name.localeCompare(b.name))
}

function roomTypeLabel(roomType) {
    return roomType.name.replace('_', ' ')
}

// The stay itself: guest counts, room type, dates, and the flagged/notes callouts for the guest.
// The room-type control depends on the screen: a single select or multi-room lines when booking,
// and a read-only room with a Change Room link when editing. {leading} sits at the start of the
// top row (the booking-channel buttons when booking).
function StayDetailsFields({
    form, setForm, excludeReservationId, leading, roomTypeLabelText = 'Room Type', roomTypeControl,
    dateLeftInset, onDateLeftInsetChange, guest, showGuestNotes, children
}) {
    return (
        <>
            <div className="flex flex-col sm:flex-row gap-4 sm:gap-10" style={{ paddingLeft: dateLeftInset }}>
                {leading}
                <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                    <Stepper
                        label="Adults"
                        value={form.adults}
                        min={1}
                        max={MAX_GUEST_COUNT - form.children}
                        onChange={adults => setForm(f => ({ ...f, adults }))}
                    />
                    <Stepper
                        label="Children"
                        value={form.children}
                        min={0}
                        max={MAX_GUEST_COUNT - form.adults}
                        onChange={childCount => setForm(f => ({ ...f, children: childCount }))}
                    />
                </div>

                <div>
                    <label className="block text-sm text-muted mb-1">{roomTypeLabelText}</label>
                    {roomTypeControl}
                </div>
            </div>

            <div>
                <div style={{ paddingLeft: dateLeftInset }}>
                    <label className="block text-sm text-muted mb-1">Check-in / Check-out</label>
                </div>
                <ReservationDatePicker
                    roomTypeId={form.roomTypeId}
                    checkInDate={form.checkInDate}
                    checkOutDate={form.checkOutDate}
                    onRangeSelected={({ checkInDate, checkOutDate }) => setForm(f => ({ ...f, checkInDate, checkOutDate }))}
                    excludeReservationId={excludeReservationId}
                    onLeftInsetChange={onDateLeftInsetChange}
                />
            </div>

            {children}

            {guest?.flagged && (
                <div className="bg-red-100 text-red-700 text-sm rounded p-2">
                    Warning: this guest is flagged — {guest.flagReason}
                </div>
            )}

            {showGuestNotes && guest?.notes && (
                <div className="bg-tan/20 text-sm rounded p-2">
                    <span className="font-medium text-muted">Guest Notes:</span> {guest.notes}
                </div>
            )}
        </>
    )
}

export function RoomTypeSelect({ value, onChange, roomTypes, unavailableRoomTypeIds }) {
    return (
        <select name="roomTypeId" value={value} onChange={onChange} className="filter-input w-full sm:w-56" required>
            <option value="">Select a room type...</option>
            {sortedRoomTypes(roomTypes).map(rt => (
                <option key={rt.id} value={rt.id} disabled={unavailableRoomTypeIds.includes(rt.id)}>
                    {roomTypeLabel(rt)}{unavailableRoomTypeIds.includes(rt.id) ? ' (Unavailable)' : ''}
                </option>
            ))}
        </select>
    )
}

export function RoomLines({ roomLines, roomTypes, onUpdate, onAdd, onRemove }) {
    return (
        <div className="flex flex-col gap-2">
            {roomLines.map((line, index) => (
                <div key={index} className="flex gap-2 items-center">
                    <select
                        value={line.roomTypeId}
                        onChange={e => onUpdate(index, 'roomTypeId', e.target.value)}
                        className="filter-input w-117"
                        required
                    >
                        <option value="">Select a room type...</option>
                        {sortedRoomTypes(roomTypes).map(rt => (
                            <option key={rt.id} value={rt.id}>{roomTypeLabel(rt)}</option>
                        ))}
                    </select>
                    <Stepper
                        value={line.quantity}
                        onChange={qty => onUpdate(index, 'quantity', qty)}
                        min={1}
                        max={roomTypes.find(rt => String(rt.id) === String(line.roomTypeId))?.availableCount ?? 1}
                    />
                    {roomLines.length > 1 && (
                        <button
                            type="button"
                            onClick={() => onRemove(index)}
                            className="p-2 text-muted hover:text-error transition-colors"
                            aria-label="Remove room"
                            title="Remove room"
                        >
                            <Trash2 size={16} />
                        </button>
                    )}
                </div>
            ))}
            <button type="button" onClick={onAdd} className="btn btn-secondary text-sm mt-2">
                + Add another room type
            </button>
        </div>
    )
}

export { roomTypeLabel }
export default StayDetailsFields
