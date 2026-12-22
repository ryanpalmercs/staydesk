import { useEffect, useState } from "react"
import { useFeatureFlags } from "../hooks/useFeatureFlags"
import WelcomePage from "../pages/WelcomePage"
import ClassicWelcomePage from "../pages/ClassicWelcomePage"

// How long to wait for the server before showing the current page anyway. The server can take
// a minute to wake up, and the public homepage shouldn't sit blank that long.
export const WELCOME_FALLBACK_MS = 3000

// The public homepage: the redesigned Welcome page when WELCOME_PAGE_ENABLED is on, otherwise the
// current one. If the server is slow or unreachable, the current page is shown and kept, rather
// than swapping pages under a visitor who's already reading.
export default function WelcomeGate() {
    const { flags, status } = useFeatureFlags()
    const [choice, setChoice] = useState(null)
    const [gaveUp, setGaveUp] = useState(false)

    useEffect(() => {
        const timer = setTimeout(() => setGaveUp(true), WELCOME_FALLBACK_MS)
        return () => clearTimeout(timer)
    }, [])

    useEffect(() => {
        if (choice) return
        if (status === 'loaded') {
            setChoice(flags.welcomePageEnabled ? 'redesigned' : 'classic')
        } else if (status === 'failed' || gaveUp) {
            setChoice('classic')
        }
    }, [choice, status, flags, gaveUp])

    if (choice === 'redesigned') {
        return <WelcomePage onlineBookingEnabled={flags.onlineBookingEnabled} />
    }

    if (choice === 'classic') {
        return <ClassicWelcomePage />
    }

    return <div className="min-h-screen bg-black" />
}
