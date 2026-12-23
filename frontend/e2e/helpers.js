import { expect } from '@playwright/test'

// Today's date (local time) moved by `days`, as yyyy-MM-dd.
export function isoDate(days = 0) {
    const d = new Date()
    d.setDate(d.getDate() + days)
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

// A guest name no earlier run has used, so each test finds its own reservation card.
export function uniqueGuest() {
    const stamp = Date.now().toString(36)
    return { firstName: 'Smoke', lastName: `Test ${stamp}`, phone: String(Date.now()).slice(-10) }
}

export function reservationCard(page, guest) {
    return page.locator('.feat-card', { hasText: `${guest.firstName} ${guest.lastName}` })
}

// Clicks a day in the reservation date picker (react-date-range), whose months are headed like
// "Dec 2026". At the test viewport the picker shows two months, which covers every date used here.
export async function pickDay(page, iso) {
    const [year, month, day] = iso.split('-').map(Number)
    const monthName = new Date(year, month - 1, 1).toLocaleString('en-US', { month: 'short' })
    const calendar = page.locator('.rdrMonth', { has: page.locator('.rdrMonthName', { hasText: `${monthName} ${year}` }) })
    await calendar.locator('.rdrDay:not(.rdrDayPassive)')
        .filter({ has: page.locator('.rdrDayNumber span', { hasText: new RegExp(`^${day}$`) }) })
        .click()
}

export async function pickStay(page, checkIn, checkOut) {
    await pickDay(page, checkIn)
    await pickDay(page, checkOut)
}

// Starts a booking and adds a brand-new guest, leaving the New Reservation form open.
export async function startBookingForNewGuest(page, guest) {
    await page.goto('/reservations')
    await page.getByRole('button', { name: 'New Reservation', exact: true }).click()
    await page.getByRole('button', { name: 'New Guest', exact: true }).click()
    await page.getByPlaceholder('First name').fill(guest.firstName)
    await page.getByPlaceholder('Last name').fill(guest.lastName)
    await page.getByPlaceholder('Phone (10 digits)').fill(guest.phone)
    await page.getByRole('button', { name: 'Add Guest', exact: true }).click()
    await expect(page.getByRole('heading', { name: `New Reservation for ${guest.firstName} ${guest.lastName}` })).toBeVisible()
}

// Picks the first room type that has a room free for the chosen dates.
// Which types are full is checked after the dates are picked, so a type can become disabled just
// after it's read: pick again from a fresh read until one sticks.
export async function pickAvailableRoomType(page) {
    const select = page.getByRole('dialog').locator('select').first()
    for (let attempt = 0; attempt < 10; attempt++) {
        const value = await select.locator('option:not([disabled])').evaluateAll(options =>
            options.map(o => o.value).find(v => v !== ''))
        try {
            await select.selectOption(value, { timeout: 2000 })
            if (await select.inputValue() === value) return
        } catch {
            // Disabled while we were choosing it; read again.
        }
    }
    throw new Error('No room type stayed available to pick')
}

// Books a walk-in for tonight, which goes straight into check-in, and checks them in on the
// record-only terminal (no card terminal is paired locally). Returns the room number given.
export async function bookAndCheckInWalkIn(page, guest) {
    await startBookingForNewGuest(page, guest)
    await page.getByRole('button', { name: 'Walk-In', exact: true }).click()
    await pickStay(page, isoDate(0), isoDate(1))
    await pickAvailableRoomType(page)
    await expect(page.getByText(/Grand Total: \$\d+\.\d{2}/)).toBeVisible()
    await page.getByRole('button', { name: 'Continue', exact: true }).click()

    await expect(page.getByRole('heading', { name: 'Assign a Room' })).toBeVisible()
    const firstRoom = page.getByRole('radio').first()
    const roomLabel = await firstRoom.locator('xpath=..').innerText()
    await firstRoom.check()
    await page.getByRole('button', { name: 'Continue', exact: true }).click()

    await page.getByRole('button', { name: 'Record Charge (No Terminal)', exact: true }).click()

    // No room has a lock in the local database, so check-in reports NO_LOCK_ASSIGNED and the
    // dialog closes on its own, with no door-code step.
    await expect(page.getByRole('dialog')).toBeHidden()

    return roomLabel.replace('Room', '').trim()
}

// Enters a paper stay for a new guest from `checkIn` to `checkOut`. The Room list has every room,
// including ones other tests' guests are in, so it tries them in order until one is free.
// `fillPayment` sets the price and what's been paid. Returns the room number used.
export async function enterPaperStay(page, guest, { checkIn, checkOut, fillPayment = async () => {} }) {
    await page.goto('/paper-stay')
    await page.getByRole('button', { name: 'New Guest', exact: true }).click()
    await page.getByPlaceholder('First name').fill(guest.firstName)
    await page.getByPlaceholder('Last name').fill(guest.lastName)
    await page.getByPlaceholder('Phone (10 digits)').fill(guest.phone)
    await page.getByRole('button', { name: 'Add Guest', exact: true }).click()

    const room = page.getByLabel('Room')
    await expect(room.locator('option').nth(1)).toBeAttached()
    await page.getByLabel('Checked in').fill(checkIn)
    await page.getByLabel('Checking out').fill(checkOut)
    await fillPayment()

    const rooms = await room.locator('option').count()
    for (let i = 1; i < rooms; i++) {
        // Read the room's name now: the form clears once the stay is entered.
        const roomNumber = (await room.locator('option').nth(i).textContent()).replace('Room', '').trim()
        await room.selectOption({ index: i })
        await page.getByRole('button', { name: 'Enter Stay', exact: true }).click()
        const entered = page.getByText(/^Entered /)
        const taken = page.getByText(/already has a stay on those dates/)
        await expect(entered.or(taken)).toBeVisible()
        if (await entered.isVisible()) {
            return roomNumber
        }
    }
    throw new Error('No room was free for the paper stay')
}
