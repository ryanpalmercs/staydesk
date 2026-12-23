import { useEffect, useState } from "react"
import { getFeatureFlags } from "../api/featureFlagsApi"

// Every feature off: what the app assumes until the server says otherwise, or if it can't be reached.
export const ALL_OFF = Object.freeze({
    multiRoomBookingEnabled: false,
    onlineBookingEnabled: false,
    remoteCheckInEnabled: false,
    quickBooksPayrollEnabled: false,
    welcomePageEnabled: false,
    inventoryEnabled: false,
    housekeepingEnabled: false
})

let pending = null

// Fetched once per page load and shared; a failed fetch is retried next time it's asked for.
export function loadFeatureFlags() {
    if (!pending) {
        pending = getFeatureFlags()
            .then(res => ({ ...ALL_OFF, ...res.data }))
            .catch(err => {
                pending = null
                throw err
            })
    }
    return pending
}

export function resetFeatureFlagsCache() {
    pending = null
}

// { flags, status }: status is 'loading', 'loaded' or 'failed'. Flags read as off until loaded.
export function useFeatureFlags() {
    const [state, setState] = useState({ flags: ALL_OFF, status: 'loading' })

    useEffect(() => {
        let live = true
        loadFeatureFlags()
            .then(flags => live && setState({ flags, status: 'loaded' }))
            .catch(() => live && setState({ flags: ALL_OFF, status: 'failed' }))
        return () => { live = false }
    }, [])

    return state
}
