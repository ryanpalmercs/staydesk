import { cardOnFilePayment, cardPayment, terminalPayment } from './paymentSource.js'
import api from './baseApi.js'

export function getReservations() {
    return api.get('/reservations')
}

export function getReservation(id) {
    return api.get(`/reservations/${id}`)
}

export function createReservation(reservation) {
    return api.post(`/reservations`, reservation)
}

export function updateReservation(id, reservation) {
    return api.put(`/reservations/${id}`, reservation)
}

// Corrects a stay booked too long by mistake. Needs a manager; the removed nights are refunded.
export function shortenStay(id, checkOutDate, approverUsername, approverPin) {
    return api.post(`/reservations/${id}/shorten`, { checkOutDate, approverUsername, approverPin })
}

export function deleteReservation(id) {
    return api.delete(`/reservations/${id}`)
}

export function getAvailableRoomsForCheckIn(id) {
    return api.get(`/reservations/${id}/available-rooms`)
}

export function assignRoom(id, roomId) {
    return api.put(`/reservations/${id}/room`, { roomId })
}

export function moveRoom(id, roomId) {
    return api.put(`/reservations/${id}/move-room`, { roomId })
}

export function checkIn(id, roomId, incidentalsPaymentMethodId, roomPaymentMethodId) {
    return api.post(`/reservations/${id}/check-in`, {
        roomId,
        incidentalsPayment: cardPayment(incidentalsPaymentMethodId),
        roomPayment: roomPaymentMethodId ? cardPayment(roomPaymentMethodId) : null
    })
}

export function checkInTerminal(id, roomId, posDeviceId = null) {
    return api.post(`/reservations/${id}/check-in`, {
        roomId,
        incidentalsPayment: terminalPayment(posDeviceId),
        roomPayment: terminalPayment(posDeviceId)
    })
}

export function checkOut(id) {
    return api.post(`/reservations/${id}/check-out`)
}

export function payFullStayNow(id, roomPaymentMethodId) {
    return api.post(`/reservations/${id}/pay-full-stay`, { payment: cardPayment(roomPaymentMethodId) })
}

export function payFullStayNowTerminal(id, posDeviceId = null) {
    return api.post(`/reservations/${id}/pay-full-stay`, { payment: terminalPayment(posDeviceId) })
}

export function extendStay(id, checkOutDate) {
    return api.post(`/reservations/${id}/extend`, { checkOutDate, payment: cardOnFilePayment() })
}

export function extendStayTerminal(id, checkOutDate, posDeviceId = null) {
    return api.post(`/reservations/${id}/extend`, { checkOutDate, payment: terminalPayment(posDeviceId) })
}

export function cancelReservation(id) {
    return api.post(`/reservations/${id}/cancel`)
}

export function setReservationLegalHold(id) {
    return api.post(`/reservations/${id}/legal-hold`)
}

export function clearReservationLegalHold(id) {
    return api.delete(`/reservations/${id}/legal-hold`)
}

export function getReservationEstimate({ rateType, guestCount, checkInDate, checkOutDate, guestId }) {
    return api.get('/reservations/estimate', { params: { rateType, guestCount, checkInDate, checkOutDate, guestId } })
}

export function getReservationEstimateWithExtras({ rateType, guestCount, checkInDate, checkOutDate, guestId, extras }) {
    return api.post('/reservations/estimate', { rateType, guestCount, checkInDate, checkOutDate, guestId, extras })
}

export function getExtendStayEstimate(id, newCheckOutDate) {
    return api.get(`/reservations/${id}/extend-stay-estimate`, { params: { newCheckOutDate } })
}

export function getCheckInEstimate(id) {
    return api.get(`/reservations/${id}/check-in-estimate`)
}

// A guest who checked in on paper and is still staying: { guestId, roomId, checkInDate,
// checkOutDate, guestCount, paperTotal (or null for the system's price), payment:
// 'PAID_IN_FULL' | 'UNPAID' | 'PARTIAL', amountPaid (for PARTIAL) }.
export function recordPaperStay(payload) {
    return api.post('/admin/reservations/paper-stay', payload)
}

export function createMultiRoomReservation(payload) {
    return api.post('/reservations/multi', payload)
}

// Booked or checked-in reservations whose folio still owes money (#355).
export function getOwingReservations() {
    return api.get('/reservations/owing')
}

// { total, paid, owed, hasCardOnFile } for a reservation's folio.
export function getStayBalance(id) {
    return api.get(`/reservations/${id}/balance`)
}

// A payment toward what the stay owes: { method: 'CARD' | 'TERMINAL' | 'CARD_ON_FILE' |
// 'OUTSIDE_SYSTEM', paymentMethodId, posDeviceId, amount }. No amount pays the whole balance.
export function collectPayment(id, payment) {
    return api.post(`/reservations/${id}/collect-payment`, payment)
}

// Who did what to a reservation and its folio, oldest first (#507).
export function getReservationHistory(id) {
    return api.get(`/reservations/${id}/history`)
}
