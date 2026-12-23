import { useEffect, useState } from "react"
import { getExtras } from "../api/extrasApi"
import { addFolioItem, getFolioByReservationId, quoteExtras } from "../api/folioApi"
import { displayPrice } from "../utils/price"
import Modal from "./Modal"
import { ExtrasChecklist, ExtrasRunningTotal, selectionsFrom, useExtrasQuote } from "./extras/ExtrasChecklist"

// Adding extras to a checked-in guest's stay, from the reservations list (#525). They're posted to
// the folio and raise what the stay owes: taken now with Collect Payment, or from the card hold at
// checkout. A new booking picks its extras with BookingExtrasModal instead.
function AddExtrasModal({ reservation, guestName, onClose }) {
    const [extras, setExtras] = useState([])
    const [folioId, setFolioId] = useState(null)
    const [loadError, setLoadError] = useState(null)
    const [quantities, setQuantities] = useState({})
    const [error, setError] = useState(null)
    const [submitting, setSubmitting] = useState(false)
    const [added, setAdded] = useState(null)

    useEffect(() => {
        Promise.all([getExtras(), getFolioByReservationId(reservation.id)])
            .then(([extrasRes, folioRes]) => {
                setExtras(extrasRes.data ?? [])
                setFolioId(folioRes.data.id)
            })
            .catch(() => setLoadError("Couldn't load the extras."))
    }, [reservation.id])

    const selections = selectionsFrom(extras, quantities)
    const quote = useExtrasQuote(s => quoteExtras(folioId, s), selections, folioId, folioId != null)

    async function handleAdd() {
        setError(null)
        setSubmitting(true)
        const done = []

        for (const selection of selections) {
            const extra = extras.find(e => e.id === selection.extraId)
            try {
                await addFolioItem(folioId, selection.extraId, selection.quantity)
                done.push(extra)
            } catch (err) {
                const reason = err.response?.status === 409 ? 'the folio is closed' : 'something went wrong'
                const already = done.length ? ` Already added: ${done.map(e => e.name).join(', ')}.` : ''
                setError(`Couldn't add ${extra.name}: ${reason}.${already}`)
                // Untick what went through, so trying again doesn't add it twice.
                setQuantities(q => ({ ...q, ...Object.fromEntries(done.map(e => [e.id, 0])) }))
                setSubmitting(false)
                if (done.length) setAdded({ names: done.map(e => e.name), total: null })
                return
            }
        }

        setSubmitting(false)
        setAdded({ names: done.map(e => e.name), total: quote?.total ?? null })
    }

    if (added && !error) {
        return (
            <Modal onClose={() => onClose(true)} size="sm">
                <h2 className="text-lg text-black font-semibold mb-4">Extras Added</h2>
                <p className="text-sm text-black mb-2">Added {added.names.join(', ')}{guestName ? ` for ${guestName}` : ''}.</p>
                {added.total != null && (
                    <p className="text-sm text-muted mb-4">
                        {displayPrice(added.total)} was added to what they owe. Take it now with Collect Payment, or it's taken from their card hold at checkout.
                    </p>
                )}
                <div className="flex justify-end">
                    <button type="button" onClick={() => onClose(true)} className="btn btn-primary">Done</button>
                </div>
            </Modal>
        )
    }

    return (
        <Modal onClose={() => onClose(added != null)} size="sm">
            <h2 className="text-lg text-black font-semibold mb-4">Add Extras{guestName ? ` for ${guestName}` : ''}</h2>

            {loadError && <p className="text-sm text-error mb-4">{loadError}</p>}
            {!loadError && folioId == null && <p className="text-sm text-muted mb-4">Loading...</p>}

            {folioId != null && <ExtrasChecklist extras={extras} quantities={quantities} onChange={setQuantities} />}
            <ExtrasRunningTotal quote={quote} />

            {error && <p className="text-sm text-error mb-4">{error}</p>}

            <div className="flex justify-end gap-3">
                <button type="button" onClick={() => onClose(added != null)} className="btn btn-secondary" disabled={submitting}>
                    {added ? 'Close' : 'Cancel'}
                </button>
                <button type="button" onClick={handleAdd} className="btn btn-primary" disabled={submitting || selections.length === 0 || !quote}>
                    {quote ? `Add ${displayPrice(quote.total)} to Stay` : 'Add to Stay'}
                </button>
            </div>
        </Modal>
    )
}

export default AddExtrasModal
