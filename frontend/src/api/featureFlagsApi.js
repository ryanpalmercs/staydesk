import api from "./baseApi"

// The public path, so the Welcome and booking pages can read it before anyone signs in.
export function getFeatureFlags() {
    return api.get('/public/feature-flags')
}
