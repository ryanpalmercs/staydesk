import { useState } from "react"

// Asks a manager to approve something on the spot with their username and PIN. The front desk stays
// signed in. onApprove(username, pin) does the action; a refused approval (403) keeps the prompt
// open so another manager can try. The approved actions save all-or-nothing, so any other failure
// means nothing was changed.
function ManagerApprovalPrompt({ reason, onApprove, onCancel }) {
    const [username, setUsername] = useState('')
    const [pin, setPin] = useState('')
    const [error, setError] = useState(null)
    const [submitting, setSubmitting] = useState(false)

    async function handleSubmit(e) {
        e.preventDefault()
        setError(null)
        setSubmitting(true)

        try {
            await onApprove(username.trim(), pin)
        } catch (err) {
            setPin('')
            setError(err?.response?.status === 403
                ? 'Manager approval denied. Check the username and PIN.'
                : (typeof err?.response?.data === 'string' && err.response.data) || 'Something went wrong, so nothing was changed. Try again.')
        }

        setSubmitting(false)
    }

    return (
        <>
            <h2 className="text-lg text-black font-semibold px-6 pt-6 pb-4">Manager Approval</h2>
            <form onSubmit={handleSubmit} className="flex flex-col gap-4 px-6 pb-6">
                <p className="text-sm text-black">{reason}</p>
                <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                    <label className="flex flex-col gap-1 text-sm text-muted">
                        Manager username
                        <input value={username} onChange={e => setUsername(e.target.value)} className="filter-input" autoComplete="off" autoFocus required />
                    </label>
                    <label className="flex flex-col gap-1 text-sm text-muted">
                        PIN
                        <input type="password" inputMode="numeric" value={pin} onChange={e => setPin(e.target.value)} className="filter-input" autoComplete="off" required />
                    </label>
                </div>

                {error && <p className="text-sm text-error">{error}</p>}

                <div className="flex justify-end gap-3">
                    <button type="button" onClick={onCancel} className="btn btn-secondary" disabled={submitting}>Cancel</button>
                    <button type="submit" className="btn btn-primary" disabled={submitting || !username || !pin}>
                        {submitting ? 'Checking...' : 'Approve'}
                    </button>
                </div>
            </form>
        </>
    )
}

export default ManagerApprovalPrompt
