import api from './baseApi'

export function getExtras() {
    return api.get('/extras')
}

// What these extras ([{ extraId, quantity }]) would cost on a new booking with these dates,
// priced as they'll be posted (#525).
export function quoteExtrasForStay(checkInDate, checkOutDate, selections) {
    return api.post('/extras/quote', { checkInDate, checkOutDate, selections })
}

export function getAllExtras() {
    return api.get('/extras/all')
}

export function createExtra(extra) {
    return api.post('/extras', extra)
}

export function updateExtra(id, extra) {
    return api.put(`/extras/${id}`, extra)
}

export function deleteExtra(id) {
    return api.delete(`/extras/${id}`)
}
