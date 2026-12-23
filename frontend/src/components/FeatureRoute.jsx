import { Navigate } from "react-router-dom"
import { useFeatureFlags } from "../hooks/useFeatureFlags"

// Shows a page only while its feature is on; otherwise sends the visitor home (or shows
// `fallback`), as if the page didn't exist. Nothing is shown while the flags load, so a hidden
// page never flashes up.
export default function FeatureRoute({ flag, fallback = <Navigate to="/" replace />, children }) {
    const { flags, status } = useFeatureFlags()

    if (status === 'loading') {
        return null
    }

    return flags[flag] ? children : fallback
}
