import { test, expect } from '@playwright/test'
import { bookAndCheckInWalkIn, enterPaperStay, isoDate, pickAvailableRoomType, pickStay, reservationCard, startBookingForNewGuest, uniqueGuest } from './helpers.js'

test('a walk-in books tonight and is checked in to a room', async ({ page }) => {
    const guest = uniqueGuest()
    const roomNumber = await bookAndCheckInWalkIn(page, guest)

    const card = reservationCard(page, guest)
    await expect(card.getByText('Checked In')).toBeVisible()
    await expect(card.getByText(`Room ${roomNumber}`)).toBeVisible()

    // The audit trail recorded both steps, under the signed-in user.
    await card.getByRole('button', { name: 'History', exact: true }).click()
    const history = page.getByRole('dialog')
    await expect(history.getByText('Booked', { exact: true })).toBeVisible()
    await expect(history.getByText(/^Checked in/)).toBeVisible()
    await expect(history.getByText(/^by Smoke Tests/).first()).toBeVisible()
    await history.getByRole('button', { name: 'Close', exact: true }).click()

    // The Dashboard offers the same actions as the list (#532): open the guest from Occupancy.
    await page.goto('/')
    await page.getByRole('button', { name: /Occupancy/ }).click()
    await page.getByRole('dialog').getByRole('button', { name: new RegExp(`${guest.firstName} ${guest.lastName}`, 'i') }).click()
    const summary = page.getByRole('dialog')
    await expect(summary.getByRole('button', { name: 'Add Extras', exact: true })).toBeVisible()
    await summary.getByRole('button', { name: 'History', exact: true }).click()
    await expect(page.getByRole('dialog').getByText(/^Checked in/)).toBeVisible()
})

test('an extra added to a checked-in guest is owed until it\'s collected', async ({ page }) => {
    const guest = uniqueGuest()
    await bookAndCheckInWalkIn(page, guest)
    const card = reservationCard(page, guest)
    await expect(card.getByText('Payment needed')).toBeHidden()

    // Add Extras right from the list (#525): tick an extra and see the running total.
    await card.getByRole('button', { name: 'Add Extras', exact: true }).click()
    const extras = page.getByRole('dialog')
    await extras.getByRole('checkbox', { name: /Pet Fee/ }).check()
    await expect(extras.getByLabel('Running total').getByText(/Pet Fee · 1 night × \$25\.00/)).toBeVisible()
    const addButton = extras.getByRole('button', { name: /^Add \$\d+\.\d{2} to Stay$/ })
    const total = (await addButton.textContent()).match(/\$(\d+\.\d{2})/)[1]
    await addButton.click()
    await expect(extras.getByText(/^Added Pet Fee/)).toBeVisible()
    await extras.getByRole('button', { name: 'Done', exact: true }).click()

    // The stay now owes exactly that total (tax included), and Collect Payment takes it.
    await expect(card.getByText('Payment needed')).toBeVisible()
    await card.getByRole('button', { name: 'Collect Payment', exact: true }).click()
    const pay = page.getByRole('dialog')
    await expect(pay.getByLabel(/Amount to pay now/)).toHaveValue(total)
    await pay.getByRole('button', { name: 'Paid Outside the System', exact: true }).click()
    await pay.getByRole('button', { name: `Record $${total} Paid`, exact: true }).click()
    await pay.getByRole('button', { name: 'Done', exact: true }).click()
    await expect(card.getByText('Payment needed')).toBeHidden()

    // Free the room for the tests after this one.
    await card.getByRole('button', { name: 'Check Out', exact: true }).click()
    await expect(card.getByText('Checked Out')).toBeVisible()
})

test('a checked-in guest is moved to another room', async ({ page }) => {
    const guest = uniqueGuest()
    const fromRoom = await bookAndCheckInWalkIn(page, guest)
    const card = reservationCard(page, guest)

    await card.getByRole('button', { name: 'Move Room', exact: true }).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog.getByRole('heading', { name: 'Move Room', exact: true })).toBeVisible()
    const roomSelect = dialog.locator('select').nth(1)
    // The free rooms load after the dialog opens.
    let toRoom
    await expect.poll(async () => {
        toRoom = await roomSelect.locator('option').evaluateAll((options, from) =>
            options.map(o => o.textContent.trim()).find(t => t.startsWith('Room ') && t !== `Room ${from}`), fromRoom)
        return toRoom
    }, { message: 'another free room of the same type' }).toBeTruthy()
    await roomSelect.selectOption({ label: toRoom })
    await dialog.getByRole('button', { name: /Move/ }).click()

    await expect(dialog).toBeHidden()
    await expect(card.getByText(toRoom, { exact: true })).toBeVisible()
    await expect(card.getByText('Checked In')).toBeVisible()
})

test('a phone booking for later is extended, gets another guest, and is cancelled', async ({ page }) => {
    const guest = uniqueGuest()
    const checkIn = isoDate(3)

    await startBookingForNewGuest(page, guest)
    await page.getByRole('button', { name: 'Phone', exact: true }).click()
    await pickStay(page, checkIn, isoDate(5))
    await pickAvailableRoomType(page)
    await page.getByText('How this is priced').click()
    await expect(page.getByText(/\d+ nights? × \$\d+\.\d{2}/).first()).toBeVisible()

    // Extras are picked in their own window, priced over the booking's 2 nights (#525).
    await page.getByRole('dialog').getByRole('button', { name: 'Add Extras', exact: true }).click()
    const extras = page.getByRole('dialog')
    await expect(extras.getByRole('heading', { name: 'Extras for This Booking' })).toBeVisible()
    await extras.getByRole('checkbox', { name: /Pet Fee/ }).check()
    await expect(extras.getByLabel('Running total').getByText(/Pet Fee · 2 nights × \$25\.00/)).toBeVisible()
    await extras.getByRole('button', { name: /^Add \$\d+\.\d{2} to Booking$/ }).click()
    const booking = page.getByRole('dialog')
    await expect(booking.getByText('Extras: Pet Fee', { exact: true })).toBeVisible()
    await expect(booking.getByRole('button', { name: 'Change Extras', exact: true })).toBeVisible()
    await page.getByRole('button', { name: 'Continue', exact: true }).click()

    await page.getByRole('button', { name: 'Skip', exact: true }).click()
    await page.getByRole('button', { name: /Pay Later/ }).click()
    await page.getByRole('button', { name: 'OK', exact: true }).click()

    const card = reservationCard(page, guest)
    await expect(card.getByText('Confirmed')).toBeVisible()
    await expect(card.getByText(`${checkIn} → ${isoDate(5)}`)).toBeVisible()

    // Extend by a night and add a second adult. The stay is unpaid, so no manager is needed.
    await card.getByRole('button', { name: 'Edit', exact: true }).click()
    await expect(page.getByRole('heading', { name: /Edit Reservation for/ })).toBeVisible()
    await page.getByRole('button', { name: 'Increase Adults', exact: true }).click()
    await pickStay(page, checkIn, isoDate(6))
    await page.getByText('How this is priced').click()
    await expect(page.getByText(/\d+ nights? × \$\d+\.\d{2}/).first()).toBeVisible()
    await page.getByRole('button', { name: 'Save', exact: true }).click()
    await expect(card.getByText(`${checkIn} → ${isoDate(6)}`)).toBeVisible()

    await card.getByRole('button', { name: 'Cancel', exact: true }).click()
    await page.getByRole('button', { name: 'Yes, Cancel', exact: true }).click()
    await expect(card.getByText('Cancelled')).toBeVisible()
})

test('a guest still here from the paper days is entered partly paid, then pays the rest in cash', async ({ page }) => {
    const guest = uniqueGuest()

    const roomNumber = await enterPaperStay(page, guest, {
        checkIn: isoDate(-3),
        checkOut: isoDate(2),
        fillPayment: async () => {
            await expect(page.getByText(/System price: \$\d+\.\d{2}/)).toBeVisible()
            await page.getByLabel(/Price charged on paper/).fill('250')
            await page.getByLabel(/Paid part of it/).check()
            await page.getByLabel('Amount paid').fill('100')
            await expect(page.getByText('$150.00 will show as owing.')).toBeVisible()
        }
    })

    await page.goto('/reservations')
    const card = reservationCard(page, guest)
    await expect(card.getByText('Checked In')).toBeVisible()
    await expect(card.getByText(`Room ${roomNumber}`, { exact: true })).toBeVisible()
    await expect(card.getByText('Payment needed')).toBeVisible()

    // The $150 still owed is collected in cash (#355).
    await card.getByRole('button', { name: 'Collect Payment', exact: true }).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog.getByLabel(/Amount to pay now/)).toHaveValue('150.00')
    await dialog.getByRole('button', { name: 'Paid Outside the System', exact: true }).click()
    await dialog.getByRole('button', { name: 'Record $150.00 Paid', exact: true }).click()
    await expect(dialog.getByText('Nothing more is owed on this stay.')).toBeVisible()
    await dialog.getByRole('button', { name: 'Done', exact: true }).click()

    await expect(card.getByText('Payment needed')).toBeHidden()
    await expect(card.getByRole('button', { name: 'Collect Payment', exact: true })).toBeHidden()
})

test('from the Calendar, a checked-in guest\'s stay is extended and its folio opened', async ({ page }) => {
    const guest = uniqueGuest()
    const roomNumber = await bookAndCheckInWalkIn(page, guest)

    // Open the stay from the Calendar (#532). Checked-out stays are hidden so this one is the
    // only "SMOKE" booking in that room.
    await page.goto('/calendar')
    await page.getByRole('button', { name: 'Checked Out', exact: true }).click()
    const booking = page.getByText(`${guest.firstName.toUpperCase()} — Room ${roomNumber}`, { exact: true }).first()
    await booking.click()

    // Extend by a night. It was checked in without a card terminal, so there's no card on file:
    // the extension is recorded without a terminal.
    let summary = page.getByRole('dialog')
    await summary.getByRole('button', { name: 'Extend Stay', exact: true }).click()
    const extend = page.getByRole('dialog')
    await extend.locator('input[type="date"]').fill(isoDate(2))
    await extend.getByRole('button', { name: 'Extend', exact: true }).click()
    await expect(extend.getByRole('heading', { name: 'No Card on File' })).toBeVisible()
    await extend.getByRole('button', { name: 'Record Charge (No Terminal)', exact: true }).click()
    await expect(extend.getByRole('heading', { name: 'Stay Extended' })).toBeVisible()
    await expect(extend.getByText(`New check-out date: ${isoDate(2)}`)).toBeVisible()
    await extend.getByRole('button', { name: 'Done', exact: true }).click()

    // The folio, from the same summary.
    await booking.click()
    summary = page.getByRole('dialog')
    await summary.getByRole('button', { name: 'View Folio', exact: true }).click()
    await expect(page.getByRole('dialog').getByRole('heading', { name: 'Folio', exact: true })).toBeVisible()
})

test('from the Dashboard, today\'s arrival is checked in and a departure checked out', async ({ page }) => {
    // Arriving today: a phone booking for tonight, paying at check-in, with no room yet.
    const arriving = uniqueGuest()
    await startBookingForNewGuest(page, arriving)
    await page.getByRole('button', { name: 'Phone', exact: true }).click()
    await pickStay(page, isoDate(0), isoDate(1))
    await pickAvailableRoomType(page)
    await page.getByRole('button', { name: 'Continue', exact: true }).click()
    await page.getByRole('button', { name: 'Skip', exact: true }).click()
    await page.getByRole('button', { name: /Pay Later/ }).click()
    await page.getByRole('button', { name: 'OK', exact: true }).click()

    // Leaving: a paper stay due out tomorrow (a paper stay can't end today), paid in full.
    const leaving = uniqueGuest()
    await enterPaperStay(page, leaving, {
        checkIn: isoDate(-2),
        checkOut: isoDate(1),
        fillPayment: () => page.getByLabel(/Paid in full/).check()
    })

    // Check the arrival in from "Checking In Today", giving them a room on the way (#532).
    await page.goto('/')
    await page.getByRole('button', { name: /Checking In Today/ }).click()
    let today = page.getByRole('dialog')
    await today.getByRole('button', { name: new RegExp(`${arriving.firstName} ${arriving.lastName}`, 'i') }).click()
    await today.getByRole('button', { name: 'Check In', exact: true }).click()
    await expect(page.getByRole('heading', { name: 'Assign a Room' })).toBeVisible()
    await page.getByRole('radio').first().check()
    await page.getByRole('button', { name: 'Continue', exact: true }).click()
    await page.getByRole('button', { name: 'Record Charge (No Terminal)', exact: true }).click()
    await expect(page.getByRole('dialog')).toBeHidden()

    // Check the departure out from "Checking Out", a day early: the folio opens.
    await page.getByRole('button', { name: /Checking Out Today/ }).click()
    today = page.getByRole('dialog')
    await today.getByRole('button', { name: 'Next day', exact: true }).click()
    await today.getByRole('button', { name: new RegExp(`${leaving.firstName} ${leaving.lastName}`, 'i') }).click()
    await today.getByRole('button', { name: 'Check Out', exact: true }).click()
    await expect(page.getByRole('dialog').getByRole('heading', { name: 'Folio', exact: true })).toBeVisible()

    // Both show their new status on the list.
    await page.goto('/reservations')
    await expect(reservationCard(page, arriving).getByText('Checked In')).toBeVisible()
    await expect(reservationCard(page, leaving).getByText('Checked Out')).toBeVisible()
})
