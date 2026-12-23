import { useEffect, useState } from "react";
import { getRooms } from "../api/roomApi";
import { getRoomTypes } from "../api/roomTypeApi";
import { getOwingReservations, getReservations } from "../api/reservationApi";
import { getGuests } from "../api/guestApi";
import { getActivityVersion } from "../api/activityApi";

// Everything the Reservations list, Dashboard and Calendar show: rooms, room types, reservations,
// guests, which reservations owe money (#355), and when it was loaded. `fetchData` reloads it all.
function useReservationData() {
    const [rooms, setRooms] = useState([])
    const [roomTypes, setRoomTypes] = useState([])
    const [reservations, setReservations] = useState([])
    const [guests, setGuests] = useState([])
    const [owingIds, setOwingIds] = useState(new Set())
    const [asOf, setAsOf] = useState(null)
    const [loading, setLoading] = useState(true)

    function fetchData() {
        return Promise.all([getRooms(), getRoomTypes(), getReservations(), getGuests(), getOwingReservations(), getActivityVersion()])
            .then(([r, rt, res, g, owing, v]) => {
                setRooms(r.data)
                setRoomTypes(rt.data)
                setReservations(res.data)
                setGuests(g.data)
                setOwingIds(new Set(owing.data.map(x => x.id)))
                setAsOf(v.data.asOf)
                setLoading(false)
            })
    }
    useEffect(() => { fetchData() }, [])

    const guestsMap = Object.fromEntries(guests.map(g => [g.id, g]))
    const roomsMap = Object.fromEntries(rooms.map(r => [r.id, r]))
    const roomTypesMap = Object.fromEntries(roomTypes.map(rt => [rt.id, rt]))
    const roomLabel = r => roomsMap[r.roomId] ? `Room ${roomsMap[r.roomId].roomNumber}` : `${roomTypesMap[r.roomTypeId]?.name.replace('_', ' ') ?? 'Room'} (unassigned)`

    return { rooms, roomTypes, reservations, guests, owingIds, guestsMap, roomsMap, roomTypesMap, roomLabel, fetchData, asOf, loading }
}

export default useReservationData
