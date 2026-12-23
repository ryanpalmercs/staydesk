import { useEffect, useState } from "react"
import { collectPayment, getStayBalance } from "../api/reservationApi"
import { displayPrice, sanitizePrice } from "../utils/price"
import Modal from "./Modal"
import PaymentMethodStep from "./PaymentMethodStep"

function serverMessage(err, fallback) {
    const data = err.response?.data
    return typeof data === 'string' && data ? data : fallback
}

// Taking a payment toward what a booked or checked-in stay owes (#355): all of it, or part.
// "Card" runs the terminal or a typed-in card; "Paid Outside the System" records cash or a card
// run on the standalone terminal, so there's one place for money the app didn't take itself.
function CollectPaymentModal({ reservation, guestName, onSaved, onClose }) {
    const [balance, setBalance] = useState(null)
    const [loadError, setLoadError] = useState(null)
    const [amount, setAmount] = useState('')
    const [step, setStep] = useState('choose')
    const [error, setError] = useState(null)
    const [submitting, setSubmitting] = useState(false)
    const [result, setResult] = useState(null)

    useEffect(() => {
        getStayBalance(reservation.id)
            .then(res => {
                setBalance(res.data)
                setAmount(Number(res.data.owed).toFixed(2))
            })
            .catch(() => setLoadError("Couldn't load what this stay owes."))
    }, [reservation.id])

    const owed = balance ? Number(balance.owed) : 0
    const paying = Number(amount)
    const amountProblem = !amount || isNaN(paying) || paying <= 0
        ? 'Enter an amount.'
        : paying > owed + 0.0001
            ? `That's more than the ${displayPrice(owed)} owed.`
            : null

    async function submit(method, extra = {}) {
        const res = await collectPayment(reservation.id, { method, amount: paying.toFixed(2), ...extra })
        setResult(res.data)
    }

    // The card and terminal forms show whatever their submit throws.
    async function submitFromCardForm(method, extra) {
        try {
            await submit(method, extra)
        } catch (err) {
            throw new Error(serverMessage(err, 'Payment failed.'))
        }
    }

    async function submitDirect(method) {
        setError(null)
        setSubmitting(true)
        try {
            await submit(method)
        } catch (err) {
            setError(serverMessage(err, err.response?.status === 409 ? 'There is no card on file to charge.' : 'Payment failed.'))
        }
        setSubmitting(false)
    }

    function goTo(next) {
        if (amountProblem) {
            setError(amountProblem)
            return
        }
        setError(null)
        setStep(next)
    }

    if (result) {
        const stillOwed = Number(result.owed)
        return (
            <Modal onClose={onSaved} size="sm">
                <h2 className="text-lg text-black font-semibold mb-4">Payment Collected</h2>
                <p className="text-sm text-black mb-2">{displayPrice(paying)} paid{guestName ? ` for ${guestName}` : ''}.</p>
                <p className="text-sm text-muted mb-4">
                    {stillOwed > 0 ? `${displayPrice(stillOwed)} is still owed.` : 'Nothing more is owed on this stay.'}
                </p>
                <div className="flex justify-end">
                    <button type="button" onClick={onSaved} className="btn btn-primary">Done</button>
                </div>
            </Modal>
        )
    }

    return (
        <Modal onClose={onClose} size="sm">
            <h2 className="text-lg text-black font-semibold mb-4">Collect Payment{guestName ? ` for ${guestName}` : ''}</h2>

            {loadError && <p className="text-sm text-error mb-4">{loadError}</p>}
            {!balance && !loadError && <p className="text-sm text-muted">Loading...</p>}

            {balance && (
                <dl className="grid grid-cols-2 gap-y-1 text-sm mb-4">
                    <dt className="text-muted">Stay total</dt>
                    <dd className="text-right text-black">{displayPrice(balance.total)}</dd>
                    <dt className="text-muted">Paid so far</dt>
                    <dd className="text-right text-black">{displayPrice(balance.paid)}</dd>
                    <dt className="text-black font-semibold">Owed</dt>
                    <dd className="text-right text-black font-semibold">{displayPrice(balance.owed)}</dd>
                </dl>
            )}

            {balance && owed <= 0 && (
                <>
                    <p className="text-sm text-muted mb-4">Nothing is owed on this stay.</p>
                    <div className="flex justify-end">
                        <button type="button" onClick={onClose} className="btn btn-secondary">Close</button>
                    </div>
                </>
            )}

            {balance && owed > 0 && step === 'choose' && (
                <div className="flex flex-col gap-4">
                    <label className="flex flex-col gap-1 text-sm text-muted">
                        Amount to pay now
                        <input
                            type="text"
                            inputMode="decimal"
                            value={amount}
                            onChange={e => setAmount(sanitizePrice(e.target.value))}
                            className="filter-input"
                        />
                        <span className="text-xs">The full amount owed, or less if they're paying part of it.</span>
                    </label>

                    {error && <p className="text-sm text-error">{error}</p>}

                    <div className="flex flex-col gap-2">
                        <button type="button" onClick={() => goTo('card')} className="btn btn-primary">Card</button>
                        {balance.hasCardOnFile && (
                            <button type="button" onClick={() => goTo('card-on-file')} className="btn btn-secondary">Card on File</button>
                        )}
                        <button type="button" onClick={() => goTo('outside')} className="btn btn-secondary">Paid Outside the System</button>
                    </div>

                    <div className="flex justify-end">
                        <button type="button" onClick={onClose} className="btn btn-secondary">Cancel</button>
                    </div>
                </div>
            )}

            {balance && owed > 0 && step === 'card' && (
                <PaymentMethodStep
                    amount={paying}
                    amountLabel="Charging"
                    submitLabel={`Charge ${displayPrice(paying)}`}
                    allowRecordOnly={false}
                    onSubmitToken={paymentMethodId => submitFromCardForm('CARD', { paymentMethodId })}
                    onSubmitTerminal={posDeviceId => submitFromCardForm('TERMINAL', { posDeviceId })}
                    onCancel={() => setStep('choose')}
                />
            )}

            {balance && owed > 0 && (step === 'card-on-file' || step === 'outside') && (
                <div className="flex flex-col gap-4">
                    <p className="text-sm text-black">
                        {step === 'outside'
                            ? `Record ${displayPrice(paying)} paid outside the system: cash, or a card run on the standalone terminal. Nothing is charged here.`
                            : `Charge ${displayPrice(paying)} to the card on file.`}
                    </p>
                    {error && <p className="text-sm text-error">{error}</p>}
                    <div className="flex justify-end gap-3">
                        <button type="button" onClick={() => { setError(null); setStep('choose') }} className="btn btn-secondary" disabled={submitting}>
                            Back
                        </button>
                        <button
                            type="button"
                            onClick={() => submitDirect(step === 'outside' ? 'OUTSIDE_SYSTEM' : 'CARD_ON_FILE')}
                            className="btn btn-primary"
                            disabled={submitting}
                        >
                            {step === 'outside' ? `Record ${displayPrice(paying)} Paid` : `Charge ${displayPrice(paying)}`}
                        </button>
                    </div>
                </div>
            )}
        </Modal>
    )
}

export default CollectPaymentModal
