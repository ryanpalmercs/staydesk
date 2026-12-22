import { useState } from "react"
import { differenceInCalendarDays, parseISO } from "date-fns"

// Whether a phone booking or future walk-in pays now or when the guest checks in.
function PayTimingStep({ checkInDate, isFutureWalkIn, onPayNow, onPayLater, onBack }) {
    const [choice, setChoice] = useState(null)
    const daysAway = checkInDate ? differenceInCalendarDays(parseISO(checkInDate), new Date()) : 0

    function optionClass(option) {
        return `bg-warm-white rounded flex-1 flex flex-col gap-1 p-4 text-left ${choice === option ? 'border-2 border-black' : 'border-2 border-tan'}`
    }

    return (
        <>
            <h2 className="text-lg text-black font-semibold px-6 pt-6 pb-4">How Should This Stay Be Paid?</h2>
            <div className="flex flex-col flex-1 min-h-0 px-6 pb-6 gap-4">
                <p className="text-sm text-muted">
                    {isFutureWalkIn
                        ? `Check-in is ${daysAway} days away — there's no guest here yet to charge.`
                        : "The guest isn't present to hand over a card right now."}
                </p>
                <div className="flex flex-col sm:flex-row gap-3">
                    <button type="button" onClick={() => setChoice(choice === 'now' ? null : 'now')} className={optionClass('now')}>
                        <span className="font-semibold text-black">Pay Now</span>
                        <p className="text-sm text-muted">
                            {isFutureWalkIn
                                ? "Charge the full stay today. Room assignment and the door code still happen when the guest actually arrives."
                                : "Collect the guest's card over the phone now and charge the full stay today."}
                        </p>
                    </button>
                    <button type="button" onClick={() => setChoice(choice === 'later' ? null : 'later')} className={optionClass('later')}>
                        <span className="font-semibold text-black">{isFutureWalkIn ? 'Pay at Check-In' : 'Pay Later (at Check-In)'}</span>
                        <p className="text-sm text-muted">
                            No charge now. The full stay will be charged via the card-present terminal when the guest actually arrives and checks in.
                        </p>
                    </button>
                </div>
                <div className="flex justify-between mt-2">
                    <button type="button" onClick={onBack} className="btn btn-secondary">Back</button>
                    <button type="button" onClick={() => choice === 'now' ? onPayNow() : onPayLater()} className="btn btn-primary" disabled={choice == null}>
                        OK
                    </button>
                </div>
            </div>
        </>
    )
}

export default PayTimingStep
