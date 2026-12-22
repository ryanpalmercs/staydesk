import { useState } from "react"
import { createGuest, setGuestNotes, updateGuest } from "../../api/guestApi"
import { formatPhone } from "../../utils/phone"
import { formatGuestName } from "../../utils/guestName"

const EMPTY_GUEST = { firstName: '', lastName: '', email: '', phoneNumber: '', smsConsent: false, guestType: 'INDIVIDUAL' }

const TITLES = {
    choice: 'New or Returning Guest?',
    guestList: 'Select Guest',
    newGuest: 'New Guest',
    confirmGuest: 'Confirm Guest Information'
}

// Picking the guest for a reservation: new or returning, the guest list, adding a guest, and
// confirming (with notes and contact edits). Calls onChosen(guestId) once a guest is confirmed or
// created. "Back" out of the first screen calls onExit, so the caller decides where that goes.
function GuestStep({ guests, reloadGuests, selectedGuestId, start = 'choice', onChosen, onExit, onCancel }) {
    const [step, setStep] = useState(start)
    const [cameFrom, setCameFrom] = useState(start)
    const [pickedId, setPickedId] = useState(selectedGuestId ?? '')
    const [searchQuery, setSearchQuery] = useState('')

    const [guestForm, setGuestForm] = useState(EMPTY_GUEST)
    const [guestFormError, setGuestFormError] = useState(null)
    const [saving, setSaving] = useState(false)
    const [editingInfo, setEditingInfo] = useState(false)

    const [editingNote, setEditingNote] = useState(false)
    const [noteDraft, setNoteDraft] = useState('')
    const [noteError, setNoteError] = useState(null)
    const [savingNote, setSavingNote] = useState(false)

    const picked = guests.find(g => g.id === Number(pickedId))

    const newGuestFlaggedMatch = guests.find(g => g.flagged && (
        (guestForm.email && g.email && g.email.toLowerCase() === guestForm.email.toLowerCase()) ||
        (guestForm.phoneNumber && g.phoneNumber === guestForm.phoneNumber)
    ))

    const visibleGuests = [...guests]
        .filter(g => formatGuestName(g).toLowerCase().includes(searchQuery.toLowerCase()))
        .sort((a, b) => formatGuestName(a).localeCompare(formatGuestName(b)))

    function goTo(next) {
        setCameFrom(step)
        setStep(next)
    }

    // Back from the guest list returns to the new/returning choice, or out of the picker if the
    // list is where it started. Back from New Guest returns to whichever screen opened it.
    function back(from) {
        if (from === 'guestList') {
            start === 'guestList' ? onExit() : setStep('choice')
        } else if (from === 'newGuest') {
            if (cameFrom === 'guestList') {
                setStep('guestList')
            } else {
                start === 'newGuest' ? onExit() : setStep('choice')
            }
        }
    }

    function handleFieldChange(e) {
        setGuestForm({ ...guestForm, [e.target.name]: e.target.value })
    }

    async function handleCreateGuest(e) {
        e.preventDefault()
        setGuestFormError(null)
        setSaving(true)

        try {
            const res = await createGuest(guestForm)
            await reloadGuests()
            setGuestForm(EMPTY_GUEST)
            onChosen(res.data.id)
        } catch (err) {
            if (err.response?.status === 400) {
                setGuestFormError('Please check the fields — phone must be 10 digits, and last name is required for individuals.')
            } else if (err.response?.status === 409) {
                setGuestFormError('A guest with that email already exists.')
            } else {
                setGuestFormError('Failed to create guest.')
            }
        }

        setSaving(false)
    }

    // Every guest field goes back on save, including the pricing flags this form doesn't show;
    // leaving them out would clear them (#471).
    function startEditingInfo() {
        setGuestForm({
            firstName: picked.firstName,
            lastName: picked.lastName,
            email: picked.email ?? '',
            phoneNumber: picked.phoneNumber,
            smsConsent: picked.smsConsent,
            guestType: picked.guestType ?? 'INDIVIDUAL',
            legacyPricing: picked.legacyPricing ?? false,
            legacyPricingAmount: picked.legacyPricingAmount ?? '',
            legacyRateType: picked.legacyRateType ?? 'NIGHTLY',
            regularGuest: picked.regularGuest ?? false
        })
        setGuestFormError(null)
        setEditingInfo(true)
    }

    async function handleUpdateInfo(e) {
        e.preventDefault()
        setGuestFormError(null)
        setSaving(true)

        try {
            await updateGuest(picked.id, guestForm)
            await reloadGuests()
            setEditingInfo(false)
        } catch (err) {
            setGuestFormError(err.response?.status === 400
                ? 'Please check the fields — phone must be 10 digits and email must be valid.'
                : 'Failed to update guest.')
        }

        setSaving(false)
    }

    function startEditingNote() {
        setNoteDraft(picked.notes || '')
        setNoteError(null)
        setEditingNote(true)
    }

    async function handleSaveNote() {
        setNoteError(null)
        setSavingNote(true)

        try {
            await setGuestNotes(picked.id, noteDraft)
            await reloadGuests()
            setEditingNote(false)
        } catch {
            setNoteError('Failed to save note.')
        }

        setSavingNote(false)
    }

    function guestTypeButtons() {
        return (
            <div className="flex gap-2">
                <button type="button" onClick={() => setGuestForm({ ...guestForm, guestType: 'INDIVIDUAL' })} className={`filter-btn${guestForm.guestType === 'INDIVIDUAL' ? ' active' : ''}`}>Individual</button>
                <button type="button" onClick={() => setGuestForm({ ...guestForm, guestType: 'BUSINESS', lastName: '' })} className={`filter-btn${guestForm.guestType === 'BUSINESS' ? ' active' : ''}`}>Business Entity</button>
            </div>
        )
    }

    function nameAndContactFields() {
        return (
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                {guestForm.guestType === 'BUSINESS' ? (
                    <input name="firstName" placeholder="Business name" value={guestForm.firstName} onChange={handleFieldChange} className="filter-input w-full min-w-0 sm:col-span-2" required />
                ) : (
                    <>
                        <input name="firstName" placeholder="First name" value={guestForm.firstName} onChange={handleFieldChange} className="filter-input w-full min-w-0" required />
                        <input name="lastName" placeholder="Last name" value={guestForm.lastName} onChange={handleFieldChange} className="filter-input w-full min-w-0" required />
                    </>
                )}
                <input name="email" placeholder="Email (optional)" value={guestForm.email} onChange={handleFieldChange} className="filter-input w-full min-w-0" />
                <input name="phoneNumber" placeholder="Phone (10 digits)" value={guestForm.phoneNumber} onChange={handleFieldChange} className="filter-input w-full min-w-0" required />
            </div>
        )
    }

    return (
        <>
            <h2 className="text-lg text-black font-semibold px-6 pt-6 pb-4">{TITLES[step]}</h2>

            {step === 'choice' && (
                <div className="flex flex-col flex-1 min-h-0 px-6 pb-6">
                    <div className="flex flex-col sm:flex-row gap-3">
                        <button type="button" onClick={() => goTo('newGuest')} className="btn btn-secondary flex-1 py-4">
                            New Guest
                        </button>
                        <button type="button" onClick={() => goTo('guestList')} className="btn btn-secondary flex-1 py-4">
                            Returning Guest
                        </button>
                    </div>

                    <div className="flex justify-end mt-auto pt-4 border-t border-tan">
                        <button type="button" onClick={onCancel} className="btn btn-secondary">Cancel</button>
                    </div>
                </div>
            )}

            {step === 'guestList' && (
                <div className="flex flex-col flex-1 min-h-0 px-6 pb-6">
                    <div className="flex items-center gap-3 mb-4">
                        <input
                            type="text"
                            value={searchQuery}
                            onChange={e => setSearchQuery(e.target.value)}
                            placeholder="Search guests..."
                            className="filter-input flex-1"
                            autoFocus
                        />
                        <button type="button" onClick={() => goTo('newGuest')} className="btn btn-secondary">New Guest</button>
                    </div>

                    <div className="flex-1 min-h-0 overflow-y-auto flex flex-col gap-1">
                        {visibleGuests.map(g => (
                            <button
                                key={g.id}
                                type="button"
                                onClick={() => { setPickedId(g.id); setEditingNote(false); setEditingInfo(false); setStep('confirmGuest') }}
                                className="filter-input flex justify-between items-center text-left hover:border-green"
                            >
                                <span>{formatGuestName(g)}</span>
                                {g.flagged && <span className="text-xs text-error font-medium">Flagged</span>}
                            </button>
                        ))}
                        {guests.length > 0 && visibleGuests.length === 0 && (
                            <p className="text-sm text-muted text-center py-4">No guests found.</p>
                        )}
                    </div>

                    <div className="flex justify-between mt-4 pt-4 border-t border-tan">
                        <button type="button" onClick={() => back('guestList')} className="btn btn-secondary">Back</button>
                        <button type="button" onClick={onCancel} className="btn btn-secondary">Cancel</button>
                    </div>
                </div>
            )}

            {step === 'newGuest' && (
                <div className="flex flex-col flex-1 min-h-0 px-6 pb-6">
                    <form onSubmit={handleCreateGuest} className="flex flex-col gap-4">
                        {guestTypeButtons()}
                        {nameAndContactFields()}

                        <label className="flex items-start gap-2 text-sm text-muted">
                            <input
                                type="checkbox"
                                checked={guestForm.smsConsent}
                                onChange={e => setGuestForm({ ...guestForm, smsConsent: e.target.checked })}
                                className="mt-1"
                            />
                            <span>
                                I agree to receive SMS text messages from Martin House Motel about this reservation (door codes,
                                check-in/checkout confirmations). Message and data rates may apply. Reply STOP to opt out, HELP for
                                help. See our <a href="/sms-terms" target="_blank" rel="noopener noreferrer" className="text-green underline">SMS Terms</a>.
                            </span>
                        </label>

                        {newGuestFlaggedMatch && (
                            <div className="bg-red-100 text-red-700 text-sm rounded p-2">
                                Warning: this guest is flagged — {newGuestFlaggedMatch.flagReason}
                            </div>
                        )}

                        {guestFormError && <p className="text-sm text-error">{guestFormError}</p>}

                        <div className="flex justify-between gap-3 mt-2">
                            <button type="button" onClick={() => back('newGuest')} className="btn btn-secondary" disabled={saving}>
                                Back
                            </button>
                            <button type="submit" className="btn btn-primary" disabled={saving}>
                                {saving ? 'Adding...' : 'Add Guest'}
                            </button>
                        </div>
                    </form>
                </div>
            )}

            {step === 'confirmGuest' && picked && (
                <div className="flex flex-col flex-1 min-h-0 px-6 pb-6">
                    {!editingInfo ? (
                        <div className="flex flex-col gap-4">
                            <div>
                                <label className="block text-sm text-muted mb-1">Name</label>
                                <p className="text-sm text-black">{formatGuestName(picked)}</p>
                            </div>
                            <div>
                                <label className="block text-sm text-muted mb-1">Email</label>
                                <p className="text-sm text-black">{picked.email || <span className="text-muted">No email on file</span>}</p>
                            </div>
                            <div>
                                <label className="block text-sm text-muted mb-1">Phone</label>
                                <p className="text-sm text-black">{formatPhone(picked.phoneNumber)}</p>
                            </div>

                            {picked.flagged && (
                                <div className="bg-red-100 text-red-700 text-sm rounded p-2">
                                    Warning: this guest is flagged — {picked.flagReason}
                                </div>
                            )}

                            <div>
                                <label className="block text-sm text-muted mb-1">Notes</label>
                                {!editingNote ? (
                                    <>
                                        <p className="text-sm text-black whitespace-pre-wrap">
                                            {picked.notes || <span className="text-muted">No notes</span>}
                                        </p>
                                        <button type="button" onClick={startEditingNote} className="text-sm font-medium text-green hover:text-black mt-1">
                                            {picked.notes ? 'Edit Note' : 'Add Note'}
                                        </button>
                                    </>
                                ) : (
                                    <div className="flex flex-col gap-2">
                                        <textarea value={noteDraft} onChange={e => setNoteDraft(e.target.value)} className="filter-input" rows={3} />
                                        {noteError && <p className="text-sm text-error">{noteError}</p>}
                                        <div className="flex justify-end gap-2">
                                            <button type="button" onClick={() => setEditingNote(false)} className="btn btn-secondary" disabled={savingNote}>
                                                Cancel
                                            </button>
                                            <button type="button" onClick={handleSaveNote} className="btn btn-primary" disabled={savingNote}>
                                                {savingNote ? 'Saving...' : 'Save'}
                                            </button>
                                        </div>
                                    </div>
                                )}
                            </div>

                            <button type="button" onClick={startEditingInfo} className="text-sm font-medium text-green hover:text-black self-start">
                                Edit Information
                            </button>
                        </div>
                    ) : (
                        <form onSubmit={handleUpdateInfo} className="flex flex-col gap-4">
                            {guestTypeButtons()}
                            {nameAndContactFields()}

                            <label className="flex items-start gap-2 text-sm text-muted">
                                <input
                                    type="checkbox"
                                    checked={guestForm.smsConsent}
                                    onChange={e => setGuestForm({ ...guestForm, smsConsent: e.target.checked })}
                                    className="mt-1"
                                />
                                <span>Guest consents to receive SMS text messages (door codes, check-in/checkout confirmations).</span>
                            </label>

                            {guestFormError && <p className="text-sm text-error">{guestFormError}</p>}

                            <div className="flex justify-end gap-3">
                                <button type="button" onClick={() => setEditingInfo(false)} className="btn btn-secondary" disabled={saving}>
                                    Cancel
                                </button>
                                <button type="submit" className="btn btn-primary" disabled={saving}>
                                    {saving ? 'Saving...' : 'Save'}
                                </button>
                            </div>
                        </form>
                    )}

                    {!editingInfo && (
                        <div className="flex justify-between mt-4 pt-4 border-t border-tan">
                            <button type="button" onClick={() => setStep('guestList')} className="btn btn-secondary">Back</button>
                            <button type="button" onClick={() => onChosen(picked.id)} className="btn btn-primary">Continue</button>
                        </div>
                    )}
                </div>
            )}
        </>
    )
}

export default GuestStep
