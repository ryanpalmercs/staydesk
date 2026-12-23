import { useState } from "react"
import { formatGuestName } from "../utils/guestName"
import StatusBadge from "../components/StatusBadge"
import NewReservationModal from "../components/reservation/NewReservationModal"
import ReservationActionButtons, { PaymentNeededBadge } from "../components/reservation-actions/ReservationActionButtons"
import useReservationScreen from "../components/reservation-actions/useReservationScreen"
import useReservationData from "../hooks/useReservationData"
import { StickyNote } from "lucide-react"
import StaleDataBanner from "../components/StaleDataBanner"
import useStaleness from "../hooks/useStaleness"

// Every reservation, filtered and sorted, with the same actions the Dashboard and Calendar offer
// (#532).
function ReservationsPage() {
    const data = useReservationData()
    const { reservations, rooms, guestsMap: guestMap, roomsMap: roomMap, roomTypesMap: roomTypeMap, owingIds, loading } = data
    const screen = useReservationScreen(data)
    const freshness = useStaleness(data.asOf)
    const [creating, setCreating] = useState(false)
    const [filters, setFilters] = useState({ dateFrom: '', dateTo: '', roomId: '', guestName: '', confirmationCode: '', status: '' })
    const [sortKey, setSortKey] = useState('checkInDate')
    const [sortDir, setSortDir] = useState('desc')
    const [expandedNoteId, setExpandedNoteId] = useState(null)

    function handleSort(key) {
        if (sortKey === key) {
            setSortDir(d => d === 'asc' ? 'desc' : 'asc')
        } else {
            setSortKey(key)
            setSortDir('asc')
        }
    }

    // A walk-in arriving today goes straight to check-in once it's booked.
    async function handleCreated(newWalkInId) {
        setCreating(false)
        await data.fetchData()
        if (newWalkInId != null) {
            screen.run('checkIn', { id: newWalkInId })
        }
    }

    function handleFilterChange(e) {
        setFilters({ ...filters, [e.target.name]: e.target.value })
    }

    const filtered = reservations.filter(res => {
        if (filters.status && res.status !== filters.status) {
            return false
        }
        if (filters.roomId === 'unassigned') {
            if (res.roomId != null) {
                return false
            }
        } else if (filters.roomId && res.roomId !== Number(filters.roomId)) {
            return false
        }
        if (filters.dateFrom && res.checkOutDate < filters.dateFrom) {
            return false
        }
        if (filters.dateTo && res.checkInDate > filters.dateTo) {
            return false
        }
        if (filters.guestName) {
            const fullName = guestMap[res.guestId]
                ? `${guestMap[res.guestId].firstName} ${guestMap[res.guestId].lastName}`.toLowerCase()
                : ''
            if (!fullName.includes(filters.guestName.toLowerCase())) {
                return false
            }
        }
        if (filters.confirmationCode && !res.confirmationCode?.includes(filters.confirmationCode.trim())) {
            return false
        }
        return true
    })

    const sorted = [...filtered].sort((a, b) => {
        let aVal, bVal
        if (sortKey === 'guestName') {
            aVal = guestMap[a.guestId] ? `${guestMap[a.guestId].lastName} ${guestMap[a.guestId].firstName}` : ''
            bVal = guestMap[b.guestId] ? `${guestMap[b.guestId].lastName} ${guestMap[b.guestId].firstName}` : ''
            return sortDir === 'asc' ? aVal.localeCompare(bVal) : bVal.localeCompare(aVal)
        }
        aVal = a[sortKey] ?? ''
        bVal = b[sortKey] ?? ''
        if (aVal < bVal) return sortDir === 'asc' ? -1 : 1
        if (aVal > bVal) return sortDir === 'asc' ? 1 : -1
        return b.id - a.id
    })

    return (
        <div>
            <div className="page-header mb-6">
                <h1 className="section-title">Reservations</h1>
                <button onClick={() => setCreating(true)} className="btn btn-primary">New Reservation</button>
            </div>

            <StaleDataBanner stale={freshness.stale} onRefresh={data.fetchData} onDismiss={freshness.dismiss} />

            <div className="filter-bar mb-6">
                <div>
                    <label className="text-muted block text-xs mb-1">From</label>
                    <input type="date" name="dateFrom" value={filters.dateFrom} onChange={handleFilterChange} className="filter-input" />
                </div>
                <div>
                    <label className="text-muted block text-xs mb-1">To</label>
                    <input type="date" name="dateTo" value={filters.dateTo} onChange={handleFilterChange} className="filter-input" />
                </div>
                <div>
                    <label className="text-muted block text-xs mb-1">Room</label>
                    <select name="roomId" value={filters.roomId} onChange={handleFilterChange} className="filter-input">
                        <option value="">All rooms</option>
                        <option value="unassigned">Unassigned</option>
                        {rooms.map(room => (
                            <option key={room.id} value={room.id}>Room {room.roomNumber}</option>
                        ))}
                    </select>
                </div>
                <div>
                    <label className="text-muted block text-xs mb-1">Status</label>
                    <select name="status" value={filters.status} onChange={handleFilterChange} className="filter-input">
                        <option value="">All statuses</option>
                        <option value="CONFIRMED">Confirmed</option>
                        <option value="CHECKED_IN">Checked In</option>
                        <option value="CHECKED_OUT">Checked Out</option>
                        <option value="CANCELLED">Cancelled</option>
                        <option value="NO_SHOW">No Show</option>
                    </select>
                </div>
                <div>
                    <label className="text-muted block text-xs mb-1">Guest</label>
                    <input name="guestName" value={filters.guestName} onChange={handleFilterChange} className="filter-input" />
                </div>
                <div>
                    <label className="text-muted block text-xs mb-1">Confirmation #</label>
                    <input name="confirmationCode" value={filters.confirmationCode} onChange={handleFilterChange} className="filter-input" />
                </div>
            </div>

            <div className="flex gap-2 mb-6 flex-wrap">
                {[
                    { key: 'guestName', label: 'Guest' },
                    { key: 'checkInDate', label: 'Check-in' },
                    { key: 'checkOutDate', label: 'Check-out' },
                    { key: 'status', label: 'Status' },
                ].map(({ key, label }) => (
                    <button
                        key={key}
                        onClick={() => handleSort(key)}
                        className={`filter-btn${sortKey === key ? ' active' : ''}`}
                    >
                        {label}{sortKey === key ? (sortDir === 'asc' ? ' ↑' : ' ↓') : ''}
                    </button>
                ))}
            </div>

            {loading ? (
                <p className="text-gray-500">Loading...</p>
            ) : (
                <div className="flex flex-col gap-3">
                    {sorted.map(res => {
                        const guest = guestMap[res.guestId]
                        const room = roomMap[res.roomId]
                        const roomType = roomTypeMap[res.roomTypeId]
                        return (
                            <div key={res.id} className="feat-card relative">
                                <PaymentNeededBadge reservation={res} owing={owingIds.has(res.id)} className="absolute top-3 left-1/2 -translate-x-1/2" />
                                <div className="flex items-start justify-between gap-4 mb-2">
                                    <div className="flex items-center gap-2">
                                        <span className="font-semibold text-black">
                                            {guest ? formatGuestName(guest) : res.guestId}
                                        </span>
                                        {guest?.notes && ['CONFIRMED', 'CHECKED_IN'].includes(res.status) && (
                                            <button
                                                type="button"
                                                title={guest.notes}
                                                onClick={() => setExpandedNoteId(prev => prev === res.id ? null : res.id)}
                                                className="text-muted cursor-help"
                                            >
                                                <StickyNote size={16} />
                                            </button>
                                        )}
                                    </div>
                                    <StatusBadge status={res.status} />
                                </div>
                                <div className="flex gap-4 text-sm text-muted mb-3">
                                    <span>{room ? `Room ${room.roomNumber}` : `${roomType?.name.replace('_', ' ') ?? 'Room'} (unassigned)`}</span>
                                    <span>{res.checkInDate} → {res.checkOutDate}</span>
                                    {res.confirmationCode && <span>Conf# {res.confirmationCode}</span>}
                                </div>
                                {expandedNoteId === res.id && (
                                    <p className="text-xs text-muted italic mb-3">{guest.notes}</p>
                                )}
                                <ReservationActionButtons reservation={res} context={screen.contextFor(res)} onRun={screen.run} />
                            </div>
                        )
                    })}
                </div>
            )}

            {creating && <NewReservationModal onSaved={handleCreated} onClose={() => setCreating(false)} />}

            {screen.element}
        </div>
    )
}

export default ReservationsPage
