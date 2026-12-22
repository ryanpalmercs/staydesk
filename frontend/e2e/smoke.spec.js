import { test, expect } from '@playwright/test'
import { bookAndCheckInWalkIn, isoDate, pickAvailableRoomType, pickStay, reservationCard, startBookingForNewGuest, uniqueGuest } from './helpers.js'

test('a walk-in books tonight and is checked in to a room', async ({ page }) => {
    const guest = uniqueGuest()
    const roomNumber = await bookAndCheckInWalkIn(page, guest)

    const card = reservationCard(page, guest)
    await expect(card.getByText('Checked In')).toBeVisible()
    await expect(card.getByText(`Room ${roomNumber}`)).toBeVisible()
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
