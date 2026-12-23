import { useEffect, useState } from "react"
import { getExtras } from "../api/extrasApi"
import { addFolioItem, getFolioByReservationId, quoteExtras } from "../api/folioApi"
import { displayPrice } from "../utils/price"
import Modal from "./Modal"
import Stepper from "./reservation/Stepper"

const MAX_QUANTITY = 10

// Posts an extra to a checked-in stay's folio, returning the message to show. Used by Edit.
export async function addExtraToFolio(folioId, extra, quantity) {
    if (!folioId) return null
    try {
        await addFolioItem(folioId, extra.id, quantity)
        return `Added ${extra.name}${quantity > 1 ? ` x${quantity}` : ''}.`
    } catch (err) {
        return err.response?.status === 409 ? 'Folio is closed.' : 'Failed to add item.'
    }
}

function quoteLineText(line) {
    const each = displayPrice(line.unitPrice)
    const count = line.quantity > 1 ? ` × ${line.quantity}` : ''
    return line.nights != null
        ? `${line.name}${count} · ${line.nights} ${line.nights === 1 ? 'night' : 'nights'} × ${each}`
        : `${line.name}${count} · ${each} each`
}

// Adding extras to a checked-in guest's stay straight from the reservations list (#525). Staff
// tick extras and set how many; the running total is priced by the server exactly as the extras
// will be posted (per night for the whole stay, tax included). Adding them raises what the stay
// owes: it can be taken now with Collect Payment, or from the card hold at checkout.
function AddExtrasModal({ reservation, guestName, onClose }) {
    const [extras, setExtras] = useState([])
    const [folioId, setFolioId] = useState(null)
    const [loadError, setLoadError] = useState(null)
    const [quantities, setQuantities] = useState({})
    const [quote, setQuote] = useState(null)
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

    const selections = extras.filter(e => quantities[e.id] > 0).map(e => ({ extraId: e.id, quantity: quantities[e.id] }))
    const selectionsKey = JSON.stringify(selections)

    useEffect(() => {
        if (folioId == null || selections.length === 0) {
            setQuote(null)
            return
        }
        let live = true
        quoteExtras(folioId, selections)
            .then(res => live && setQuote(res.data))
            .catch(() => live && setQuote(null))
        return () => { live = false }
    }, [folioId, selectionsKey])

    function toggle(extra) {
        setQuantities(q => ({ ...q, [extra.id]: q[extra.id] > 0 ? 0 : 1 }))
    }

    function setQuantity(extra, quantity) {
        setQuantities(q => ({ ...q, [extra.id]: quantity }))
    }

    async function handleAdd() {
        setError(null)
        setSubmitting(true)
        const done = []
        const doneIds = []

        for (const selection of selections) {
            const extra = extras.find(e => e.id === selection.extraId)
            try {
                await addFolioItem(folioId, selection.extraId, selection.quantity)
                done.push(extra.name)
                doneIds.push(extra.id)
            } catch (err) {
                const reason = err.response?.status === 409 ? 'the folio is closed' : 'something went wrong'
                setError(`Couldn't add ${extra.name}: ${reason}.${done.length ? ` Already added: ${done.join(', ')}.` : ''}`)
                setSubmitting(false)
                // Untick what went through, so trying again doesn't add it twice.
                setQuantities(q => Object.fromEntries(Object.entries(q).map(([id, n]) => [id, doneIds.includes(Number(id)) ? 0 : n])))
                if (done.length) setAdded({ names: done, total: null })
                return
            }
        }

        setSubmitting(false)
        setAdded({ names: done, total: quote?.total ?? null })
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

            {folioId != null && extras.length === 0 && <p className="text-sm text-muted mb-4">No extras are set up.</p>}

            {folioId != null && extras.length > 0 && (
                <ul className="flex flex-col gap-2 mb-4">
                    {extras.map(extra => {
                        const quantity = quantities[extra.id] ?? 0
                        return (
                            <li key={extra.id} className={`filter-input flex items-center justify-between gap-3 ${quantity > 0 ? 'border-green' : ''}`}>
                                <label className="flex items-center gap-2 cursor-pointer flex-1">
                                    <input type="checkbox" checked={quantity > 0} onChange={() => toggle(extra)} />
                                    <span className="text-black">{extra.name}</span>
                                    <span className="text-sm text-muted">
                                        {displayPrice(extra.price)}{extra.billingType === 'PER_NIGHT' ? ' a night' : ' each'}
                                    </span>
                                </label>
                                {quantity > 0 && (
                                    <Stepper name={extra.name} value={quantity} min={1} max={MAX_QUANTITY} onChange={n => setQuantity(extra, n)} />
                                )}
                            </li>
                        )
                    })}
                </ul>
            )}

            {quote && quote.lines.length > 0 && (
                <div className="text-sm border-t border-tan pt-3 mb-4" aria-label="Running total">
                    <ul className="flex flex-col gap-0.5 text-muted">
                        {quote.lines.map(line => (
                            <li key={line.extraId} className="flex justify-between gap-3">
                                <span>{quoteLineText(line)}</span>
                                <span>{displayPrice(line.subtotal)}</span>
                            </li>
                        ))}
                        {quote.lines.some(line => Number(line.tax) > 0) && (
                            <li className="flex justify-between gap-3">
                                <span>Tax</span>
                                <span>{displayPrice(quote.lines.reduce((sum, line) => sum + Number(line.tax), 0))}</span>
                            </li>
                        )}
                    </ul>
                    <p className="flex justify-between gap-3 text-black font-semibold mt-1">
                        <span>Total</span>
                        <span>{displayPrice(quote.total)}</span>
                    </p>
                </div>
            )}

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
