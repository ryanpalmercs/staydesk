// Why a stay costs what it does: consecutive nights with the same price and reason are grouped,
// e.g. "3 nights × $60.00 — Standard rate" and "2 nights × $90.00 — Fair week".

const BASIS_LABELS = {
    BASE: 'Standard rate',
    REGULAR: 'Regular guest rate',
    LEGACY: 'Grandfathered rate'
}

export function basisLabel(basis) {
    if (basis?.startsWith('OVERRIDE:')) {
        return basis.slice('OVERRIDE:'.length) || 'Special rate'
    }
    return BASIS_LABELS[basis] ?? basis
}

export function groupNights(nights) {
    const groups = []
    for (const night of nights ?? []) {
        const last = groups[groups.length - 1]
        if (last && last.amount === night.amount && last.basis === night.basis) {
            last.count += 1
        } else {
            groups.push({ amount: night.amount, basis: night.basis, count: 1 })
        }
    }
    return groups
}

function PriceBreakdown({ nights }) {
    const groups = groupNights(nights)

    if (groups.length === 0) {
        return null
    }

    return (
        <details className="text-sm text-muted">
            <summary className="cursor-pointer">How this is priced</summary>
            <ul className="mt-1 flex flex-col gap-0.5">
                {groups.map((group, i) => (
                    <li key={i}>
                        {group.count} {group.count === 1 ? 'night' : 'nights'} × ${Number(group.amount).toFixed(2)} — {basisLabel(group.basis)}
                    </li>
                ))}
            </ul>
        </details>
    )
}

export default PriceBreakdown
