import { useState } from "react"

// Choosing extras. When booking (onStage), picks are staged and charged with the reservation.
// For a checked-in guest (onAddNow), each pick is posted to the folio right away.
function ExtrasPicker({ extras, staged = [], onStage, onRemoveStaged, onAddNow }) {
    const [selectedExtraId, setSelectedExtraId] = useState('')
    const [quantity, setQuantity] = useState(1)
    const [message, setMessage] = useState(null)

    async function handleAdd() {
        const extra = extras.find(e => e.id === Number(selectedExtraId))
        if (!extra) return

        if (onAddNow) {
            setMessage(null)
            setMessage(await onAddNow(extra, Number(quantity)))
        } else {
            onStage({ extraId: extra.id, name: extra.name, price: extra.price, billingType: extra.billingType, quantity: Number(quantity) })
        }

        setSelectedExtraId('')
        setQuantity(1)
    }

    return (
        <div className="flex flex-col gap-2">
            <div className="flex gap-2 items-end">
                <select value={selectedExtraId} onChange={e => setSelectedExtraId(e.target.value)} className="filter-input flex-1">
                    <option value="">Select an extra...</option>
                    {extras.map(extra => (
                        <option key={extra.id} value={extra.id}>
                            {extra.name} (${extra.price.toFixed(2)}{extra.billingType === 'PER_NIGHT' ? '/night' : ''})
                        </option>
                    ))}
                </select>
                <input type="number" min="1" value={quantity} onChange={e => setQuantity(e.target.value)} className="filter-input w-20" />
                <button type="button" onClick={handleAdd} className="btn btn-secondary">Add</button>
            </div>

            {onAddNow && message && <p className="text-sm text-muted">{message}</p>}

            {!onAddNow && staged.length > 0 && (
                <ul className="flex flex-col gap-1">
                    {staged.map((item, i) => (
                        <li key={i} className="flex justify-between items-center text-sm text-black">
                            <span>
                                {item.name} x{item.quantity} (${item.price.toFixed(2)}{item.billingType === 'PER_NIGHT' ? '/night' : ''})
                            </span>
                            <button type="button" onClick={() => onRemoveStaged(i)} className="text-xs text-error hover:underline">
                                Remove
                            </button>
                        </li>
                    ))}
                </ul>
            )}
        </div>
    )
}

export default ExtrasPicker
