import { useState } from "react"
import { useAuth } from "../../contexts/AuthContext"
import ReservationSummaryModal from "../ReservationSummaryModal"
import useReservationActionRunner from "./useReservationActionRunner"

// What a screen that shows reservations needs to offer their actions (#532), over the data from
// hooks/useReservationData:
//   contextFor(r)     what decides a reservation's actions (role, whether it owes, all reservations)
//   run(key, r)       start an action
//   openSummary(id)   open a reservation's summary (Dashboard, Calendar), with its actions
//   element           the open pop-up and any error, for the screen to render
export default function useReservationScreen(data) {
    const { role } = useAuth()
    const [summaryId, setSummaryId] = useState(null)
    const runner = useReservationActionRunner({
        reservations: data.reservations,
        guestsMap: data.guestsMap,
        roomsMap: data.roomsMap,
        onChanged: data.fetchData
    })

    const contextFor = r => ({ role, owing: data.owingIds.has(r.id), reservations: data.reservations })
    const summary = summaryId != null ? data.reservations.find(r => r.id === summaryId) : null

    const element = (
        <>
            {summary && (
                <ReservationSummaryModal
                    reservation={summary}
                    guest={data.guestsMap[summary.guestId]}
                    roomLabel={data.roomLabel(summary)}
                    context={contextFor(summary)}
                    onRun={runner.run}
                    onClose={() => setSummaryId(null)}
                />
            )}
            {runner.element}
            {runner.error && (
                <p className="text-sm text-error mt-3" role="alert">
                    {runner.error}{' '}
                    <button type="button" onClick={runner.clearError} className="underline">Dismiss</button>
                </p>
            )}
        </>
    )

    return { contextFor, run: runner.run, openSummary: setSummaryId, element }
}
