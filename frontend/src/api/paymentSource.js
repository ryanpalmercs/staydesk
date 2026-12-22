// How a payment is made, in the shape the backend's PaymentSourceRequest expects.

export function cardPayment(paymentMethodId) {
    return { type: 'CARD', paymentMethodId }
}

// No device means record-only (the card is run on a standalone machine), when that's enabled.
export function terminalPayment(posDeviceId = null) {
    return { type: 'TERMINAL', posDeviceId }
}

export function cardOnFilePayment() {
    return { type: 'CARD_ON_FILE' }
}
