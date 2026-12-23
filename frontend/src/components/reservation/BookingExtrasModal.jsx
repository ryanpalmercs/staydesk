import { useState } from "react"
import { quoteExtrasForStay } from "../../api/extrasApi"
import { displayPrice } from "../../utils/price"
import Modal from "../Modal"
import { ExtrasChecklist, ExtrasRunningTotal, selectionsFrom, useExtrasQuote } from "../extras/ExtrasChecklist"

// Picking extras for a new booking (#525). Nothing is charged here: the picks go back to the
// booking and are posted with it. Priced over the booking's dates, as they'll be posted.
function BookingExtrasModal({ extras, checkInDate, checkOutDate, staged, onChoose, onClose }) {
    const [quantities, setQuantities] = useState(() => Object.fromEntries(staged.map(item => [item.extraId, item.quantity])))
    const datesPicked = Boolean(checkInDate && checkOutDate && checkOutDate > checkInDate)

    const selections = selectionsFrom(extras, quantities)
    const quote = useExtrasQuote(s => quoteExtrasForStay(checkInDate, checkOutDate, s), selections, `${checkInDate}/${checkOutDate}`, datesPicked)

    function handleChoose() {
        onChoose(selections.map(({ extraId, quantity }) => {
            const extra = extras.find(e => e.id === extraId)
            return { extraId, name: extra.name, price: extra.price, billingType: extra.billingType, quantity }
        }))
    }

    return (
        <Modal onClose={onClose} size="sm">
            <h2 className="text-lg text-black font-semibold mb-4">Extras for This Booking</h2>

            <ExtrasChecklist extras={extras} quantities={quantities} onChange={setQuantities} />
            {datesPicked
                ? <ExtrasRunningTotal quote={quote} />
                : selections.length > 0 && <p className="text-sm text-muted mb-4">Pick the dates to see the total.</p>}

            <div className="flex justify-end gap-3">
                <button type="button" onClick={onClose} className="btn btn-secondary">Cancel</button>
                <button type="button" onClick={handleChoose} className="btn btn-primary">
                    {selections.length === 0
                        ? (staged.length ? 'Remove Extras' : 'No Extras')
                        : quote ? `Add ${displayPrice(quote.total)} to Booking` : 'Add to Booking'}
                </button>
            </div>
        </Modal>
    )
}

export default BookingExtrasModal
