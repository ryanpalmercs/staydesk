import { test as setup, expect } from '@playwright/test'
import { runSql, runSqlFile } from './db.js'

// Runs once before the smoke tests: clears the local database's test data, makes sure the test
// user exists locally, and signs in through the real login page, saving the session for the tests.
setup('reset the local database and sign in', async ({ page, request }) => {
    const email = process.env.E2E_EMAIL
    const password = process.env.E2E_PASSWORD
    const supabaseUrl = process.env.VITE_SUPABASE_URL
    const anonKey = process.env.VITE_SUPABASE_ANON_KEY

    expect(email && password, 'Set E2E_EMAIL and E2E_PASSWORD in frontend/.env.e2e.local (see e2e/README.md)').toBeTruthy()

    runSqlFile('frontend/e2e/reset.sql')
    runSqlFile('backend/scripts/seedlocaldevdata.sql')

    // The local database needs an account row for the test user, or /me has nothing to return.
    // It's marked as having seen every release note, so the What's New modal stays out of the way.
    const token = await request.post(`${supabaseUrl}/auth/v1/token?grant_type=password`, {
        headers: { apikey: anonKey },
        data: { email, password }
    })
    expect(token.ok(), `Supabase sign-in for ${email} failed: ${await token.text()}`).toBeTruthy()
    const { user } = await token.json()
    expect(user.app_metadata?.role, 'The test user needs app_metadata.role = ADMIN').toBe('ADMIN')

    runSql(`INSERT INTO accounts (id, kind, display_name, last_seen_release_notes_id)
            VALUES ('${user.id}', 'SYSTEM_ADMIN', 'Smoke Tests', 2147483647)
            ON CONFLICT (id) DO UPDATE SET active = TRUE, last_seen_release_notes_id = 2147483647`)

    await page.goto('/login')
    // The login labels aren't tied to their inputs, so the fields are found by type.
    await page.locator('input[type="text"]').fill(email)
    await page.locator('input[type="password"]').fill(password)
    await page.getByRole('button', { name: 'Sign in' }).click()
    await expect(page).not.toHaveURL(/\/login/)

    await page.context().storageState({ path: 'e2e/.auth/admin.json' })
})
