import { Navigate } from "react-router-dom"
import { useAuth } from "../contexts/AuthContext"
import { useFeatureFlags } from "../hooks/useFeatureFlags"
import { homePath } from "../utils/homePath"

// Sends a signed-in user to their home page (see homePath), once the feature flags are known.
export default function HomeRedirect() {
    const { role, user } = useAuth()
    const { flags, status } = useFeatureFlags()

    if (status === 'loading') {
        return null
    }

    return <Navigate to={homePath(role, flags, user?.id)} replace />
}
