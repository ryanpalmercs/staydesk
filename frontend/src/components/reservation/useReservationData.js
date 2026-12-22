import { useCallback, useEffect, useState } from "react"
import { getReservationEstimateWithExtras } from "../../api/reservationApi"
import { getRoomTypes, getUnavailableRoomTypeIds } from "../../api/roomTypeApi"
import { getGuests } from "../../api/guestApi"
import { getFeatureFlags } from "../../api/featureFlagsApi"
import { getExtras } from "../../api/extrasApi"

// What both the new and edit reservation screens load: room types, guests, the multi-room flag
// and the extras catalog, plus the two lookups that follow the chosen dates (which room types are
// unavailable, and the server's estimate for the stay). The server decides the price; this only
// asks for it.
export function useReservationData({ loadExtras }) {
    const [roomTypes, setRoomTypes] = useState([])
    const [guests, setGuests] = useState([])
    const [multiRoomBookingEnabled, setMultiRoomBookingEnabled] = useState(false)
    const [extras, setExtras] = useState([])

    const reloadGuests = useCallback(async () => {
        const res = await getGuests()
        setGuests(res.data ?? [])
        return res.data ?? []
    }, [])

    useEffect(() => {
        getRoomTypes().then(res => setRoomTypes(res.data ?? []))
        reloadGuests()
        getFeatureFlags()
            .then(res => setMultiRoomBookingEnabled(res.data.multiRoomBookingEnabled))
            .catch(() => setMultiRoomBookingEnabled(false))

        if (loadExtras) {
            getExtras().then(res => setExtras(res.data ?? []))
        }
    }, [loadExtras, reloadGuests])

    return { roomTypes, guests, reloadGuests, multiRoomBookingEnabled, extras }
}

export function useUnavailableRoomTypes(checkInDate, checkOutDate, excludeReservationId) {
    const [unavailableRoomTypeIds, setUnavailableRoomTypeIds] = useState([])

    useEffect(() => {
        if (!checkInDate || !checkOutDate) {
            setUnavailableRoomTypeIds([])
            return
        }
        let cancelled = false
        getUnavailableRoomTypeIds(checkInDate, checkOutDate, excludeReservationId)
            .then(res => { if (!cancelled) setUnavailableRoomTypeIds(res.data ?? []) })
            .catch(() => { if (!cancelled) setUnavailableRoomTypeIds([]) })
        return () => { cancelled = true }
    }, [checkInDate, checkOutDate, excludeReservationId])

    return unavailableRoomTypeIds
}

// The tier sent along is only for API compatibility: the server derives it from the nights.
export function useStayEstimate({ checkInDate, checkOutDate, guestCount, guestId, extraSelections }) {
    const [estimate, setEstimate] = useState(null)
    const extrasKey = JSON.stringify(extraSelections ?? [])

    useEffect(() => {
        if (!checkInDate || !checkOutDate) {
            setEstimate(null)
            return
        }
        let cancelled = false
        getReservationEstimateWithExtras({
            rateType: 'NIGHTLY', guestCount, checkInDate, checkOutDate,
            guestId: guestId || undefined,
            extras: JSON.parse(extrasKey)
        })
            .then(res => { if (!cancelled) setEstimate(res.data) })
            .catch(() => { if (!cancelled) setEstimate(null) })
        return () => { cancelled = true }
    }, [checkInDate, checkOutDate, guestCount, guestId, extrasKey])

    return estimate
}

// The server's reason for a failure, when it sent one as plain text.
export function serverMessage(err, fallback) {
    const body = err?.response?.data
    return typeof body === 'string' && body.trim() ? body : fallback
}
