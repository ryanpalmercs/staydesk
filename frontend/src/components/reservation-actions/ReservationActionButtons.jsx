import { actionsFor, needsPayment } from "./reservationActions"

const LINK = "text-sm font-medium disabled:opacity-50 disabled:cursor-not-allowed"

// A reservation's actions, from reservationActions.js, so every screen offers the same ones (#532).
// `variant` is "links" for the Reservations list's cards, "buttons" for the summary pop-up.
export default function ReservationActionButtons({ reservation, context, onRun, variant = "links" }) {
    const actions = actionsFor(reservation, context)

    return (
        <div className={variant === "links" ? "flex flex-wrap gap-4 justify-end" : "flex flex-wrap gap-3 justify-center"}>
            {actions.map(action => {
                const className = variant === "links"
                    ? `${LINK} ${action.primary ? 'text-green hover:text-black' : 'text-muted hover:text-green disabled:hover:text-muted'}`
                    : `btn ${action.primary ? 'btn-primary' : 'btn-secondary'} disabled:opacity-50 disabled:cursor-not-allowed`
                return (
                    <button
                        key={action.key}
                        type="button"
                        onClick={() => onRun(action.key, reservation)}
                        className={className}
                        disabled={action.blockedReason != null}
                        title={action.blockedReason ?? undefined}
                    >
                        {action.label}
                    </button>
                )
            })}
        </div>
    )
}

// The "Payment needed" badge, shown by the same rule everywhere.
export function PaymentNeededBadge({ reservation, owing, className = "" }) {
    if (!needsPayment(reservation, owing)) return null
    return (
        <span className={`inline-block px-2 py-0.5 rounded text-xs font-medium bg-amber-100 text-amber-800 border border-amber-300 ${className}`}>
            Payment needed
        </span>
    )
}
