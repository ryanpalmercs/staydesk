import { describe, expect, it } from 'vitest'
import { homePath } from './homePath'

describe('homePath', () => {
    it('sends housekeeping staff to the housekeeping board while it is on', () => {
        expect(homePath('HOUSEKEEPING', { housekeepingEnabled: true }, 'u-1')).toBe('/housekeeping')
    })

    it('sends housekeeping staff to their timesheet while the board is off, so they can still clock in', () => {
        expect(homePath('HOUSEKEEPING', { housekeepingEnabled: false }, 'u-1')).toBe('/timesheet/u-1')
    })

    it('sends everyone else to the dashboard either way', () => {
        for (const role of ['ADMIN', 'MANAGER', 'FRONT_DESK']) {
            expect(homePath(role, { housekeepingEnabled: false }, 'u-1')).toBe('/')
            expect(homePath(role, { housekeepingEnabled: true }, 'u-1')).toBe('/')
        }
    })
})
