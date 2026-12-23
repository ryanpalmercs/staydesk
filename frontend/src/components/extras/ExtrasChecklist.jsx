import { useEffect, useState } from "react"
import { displayPrice } from "../../utils/price"
import Stepper from "../reservation/Stepper"

const MAX_QUANTITY = 10

// The extras ticked so far, as [{ extraId, quantity }] in catalog order.
export function selectionsFrom(extras, quantities) {
    return extras.filter(e => quantities[e.id] > 0).map(e => ({ extraId: e.id, quantity: quantities[e.id] }))
}

// The server's price for the ticked extras (null while there are none, or it can't be priced).
// `fetchQuote(selections)` returns the request: by folio for a checked-in stay, by dates for a
// booking. Both price them exactly as they'll be posted (#525). `scope` is what the price depends
// on besides the selections (the folio, or the dates), so it's re-priced when that changes.
export function useExtrasQuote(fetchQuote, selections, scope, ready = true) {
    const [quote, setQuote] = useState(null)
    const key = JSON.stringify(selections)

    useEffect(() => {
        if (!ready || selections.length === 0) {
            setQuote(null)
            return
        }
        let live = true
        fetchQuote(selections)
            .then(res => live && setQuote(res.data))
            .catch(() => live && setQuote(null))
        return () => { live = false }
    }, [key, scope, ready])

    return quote
}

function lineText(line) {
    const each = displayPrice(line.unitPrice)
    const count = line.quantity > 1 ? ` × ${line.quantity}` : ''
    return line.nights != null
        ? `${line.name}${count} · ${line.nights} ${line.nights === 1 ? 'night' : 'nights'} × ${each}`
        : `${line.name}${count} · ${each} each`
}

// Each extra with a checkbox and, once ticked, how many. `quantities` is { [extraId]: n }.
export function ExtrasChecklist({ extras, quantities, onChange }) {
    if (extras.length === 0) {
        return <p className="text-sm text-muted mb-4">No extras are set up.</p>
    }

    return (
        <ul className="flex flex-col gap-2 mb-4">
            {extras.map(extra => {
                const quantity = quantities[extra.id] ?? 0
                return (
                    <li key={extra.id} className={`filter-input flex items-center justify-between gap-3 ${quantity > 0 ? 'border-green' : ''}`}>
                        <label className="flex items-center gap-2 cursor-pointer flex-1">
                            <input type="checkbox" checked={quantity > 0} onChange={() => onChange({ ...quantities, [extra.id]: quantity > 0 ? 0 : 1 })} />
                            <span className="text-black">{extra.name}</span>
                            <span className="text-sm text-muted">
                                {displayPrice(extra.price)}{extra.billingType === 'PER_NIGHT' ? ' a night' : ' each'}
                            </span>
                        </label>
                        {quantity > 0 && (
                            <Stepper name={extra.name} value={quantity} min={1} max={MAX_QUANTITY}
                                onChange={n => onChange({ ...quantities, [extra.id]: n })} />
                        )}
                    </li>
                )
            })}
        </ul>
    )
}

// The running total, like "How this is priced": one line per extra with its math, tax, total.
export function ExtrasRunningTotal({ quote }) {
    if (!quote || quote.lines.length === 0) {
        return null
    }

    const tax = quote.lines.reduce((sum, line) => sum + Number(line.tax), 0)

    return (
        <div className="text-sm border-t border-tan pt-3 mb-4" aria-label="Running total">
            <ul className="flex flex-col gap-0.5 text-muted">
                {quote.lines.map(line => (
                    <li key={line.extraId} className="flex justify-between gap-3">
                        <span>{lineText(line)}</span>
                        <span>{displayPrice(line.subtotal)}</span>
                    </li>
                ))}
                {tax > 0 && (
                    <li className="flex justify-between gap-3">
                        <span>Tax</span>
                        <span>{displayPrice(tax)}</span>
                    </li>
                )}
            </ul>
            <p className="flex justify-between gap-3 text-black font-semibold mt-1">
                <span>Total</span>
                <span>{displayPrice(quote.total)}</span>
            </p>
        </div>
    )
}
