import { test, expect } from '@playwright/test'
import { bookAndCheckInWalkIn, isoDate, pickAvailableRoomType, pickStay, reservationCard, startBookingForNewGuest, uniqueGuest } from './helpers.js'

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

    await page.goto('/paper-stay')
    await page.getByRole('button', { name: 'New Guest', exact: true }).click()
    await page.getByPlaceholder('First name').fill(guest.firstName)
    await page.getByPlaceholder('Last name').fill(guest.lastName)
    await page.getByPlaceholder('Phone (10 digits)').fill(guest.phone)
    await page.getByRole('button', { name: 'Add Guest', exact: true }).click()

    const room = page.getByLabel('Room')
    const roomNumber = await room.locator('option').nth(1).textContent()
    await room.selectOption({ index: 1 })
    await page.getByLabel('Checked in').fill(isoDate(-3))
    await page.getByLabel('Checking out').fill(isoDate(2))
    await expect(page.getByText(/System price: \$\d+\.\d{2}/)).toBeVisible()
    await page.getByLabel(/Price charged on paper/).fill('250')
    await page.getByLabel(/Paid part of it/).check()
    await page.getByLabel('Amount paid').fill('100')
    await expect(page.getByText('$150.00 will show as owing.')).toBeVisible()
    await page.getByRole('button', { name: 'Enter Stay', exact: true }).click()

    await expect(page.getByText(new RegExp(`Entered .* in ${roomNumber}`))).toBeVisible()

    await page.goto('/reservations')
    const card = reservationCard(page, guest)
    await expect(card.getByText('Checked In')).toBeVisible()
    await expect(card.getByText(roomNumber.trim(), { exact: true })).toBeVisible()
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
