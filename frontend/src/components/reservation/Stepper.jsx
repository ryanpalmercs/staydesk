import { CircleMinus, CirclePlus } from "lucide-react"

// `name` labels the buttons for screen readers when there's no visible label.
function Stepper({ label, name, value, min, max, onChange }) {
    return (
        <div>
            {label && <label className="block text-sm text-muted mb-1">{label}</label>}
            <div className="flex items-center justify-center gap-3">
                <button type="button" onClick={() => onChange(Math.max(min, value - 1))} disabled={value <= min}
                    className="w-8 h-8 flex items-center justify-center p-0 color-tan" aria-label={`Decrease ${label ?? name ?? 'quantity'}`}>
                    <CircleMinus size={18} />
                </button>
                <span className="w-6 text-center">{value}</span>
                <button type="button" onClick={() => onChange(Math.min(max, value + 1))} disabled={value >= max}
                    className="w-8 h-8 flex items-center justify-center p-0 color-tan" aria-label={`Increase ${label ?? name ?? 'quantity'}`}>
                    <CirclePlus size={18} />
                </button>
            </div>
        </div>
    )
}

export default Stepper
