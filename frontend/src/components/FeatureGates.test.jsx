import { act, render, screen } from '@testing-library/react'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('../api/featureFlagsApi', () => ({ getFeatureFlags: vi.fn() }))
vi.mock('../pages/WelcomePage', () => ({
    default: ({ onlineBookingEnabled }) => <p>Redesigned welcome (booking {onlineBookingEnabled ? 'on' : 'off'})</p>
}))
vi.mock('../pages/ClassicWelcomePage', () => ({ default: () => <p>Classic welcome</p> }))

import { getFeatureFlags } from '../api/featureFlagsApi'
import { loadFeatureFlags, resetFeatureFlagsCache } from '../hooks/useFeatureFlags'
import FeatureRoute from './FeatureRoute'
import WelcomeGate, { WELCOME_FALLBACK_MS } from './WelcomeGate'

function flagsResponse(flags) {
    return Promise.resolve({ data: flags })
}

beforeEach(() => {
    resetFeatureFlagsCache()
    getFeatureFlags.mockReset()
})

describe('loadFeatureFlags', () => {
    it('asks the server once and shares the answer, filling in anything missing as off', async () => {
        getFeatureFlags.mockReturnValue(flagsResponse({ inventoryEnabled: true }))

        const first = await loadFeatureFlags()
        const second = await loadFeatureFlags()

        expect(getFeatureFlags).toHaveBeenCalledTimes(1)
        expect(first).toBe(second)
        expect(first.inventoryEnabled).toBe(true)
        expect(first.onlineBookingEnabled).toBe(false)
    })

    it('asks again after a failure', async () => {
        getFeatureFlags.mockRejectedValueOnce(new Error('down')).mockReturnValue(flagsResponse({}))

        await expect(loadFeatureFlags()).rejects.toThrow('down')
        await loadFeatureFlags()

        expect(getFeatureFlags).toHaveBeenCalledTimes(2)
    })
})

describe('FeatureRoute', () => {
    function renderAt(flags) {
        getFeatureFlags.mockReturnValue(flags instanceof Promise ? flags : flagsResponse(flags))
        return render(
            <MemoryRouter initialEntries={['/book']}>
                <Routes>
                    <Route path="/" element={<p>Home</p>} />
                    <Route path="/book" element={<FeatureRoute flag="onlineBookingEnabled"><p>Booking page</p></FeatureRoute>} />
                </Routes>
            </MemoryRouter>
        )
    }

    it('shows the page while its feature is on', async () => {
        renderAt({ onlineBookingEnabled: true })
        expect(await screen.findByText('Booking page')).toBeInTheDocument()
    })

    it('sends the visitor home while its feature is off', async () => {
        renderAt({ onlineBookingEnabled: false })
        expect(await screen.findByText('Home')).toBeInTheDocument()
        expect(screen.queryByText('Booking page')).not.toBeInTheDocument()
    })

    it('shows the fallback instead of going home, when one is given', async () => {
        getFeatureFlags.mockReturnValue(flagsResponse({ housekeepingEnabled: false }))
        render(
            <MemoryRouter initialEntries={['/housekeeping']}>
                <Routes>
                    <Route path="/" element={<p>Home</p>} />
                    <Route path="/housekeeping" element={
                        <FeatureRoute flag="housekeepingEnabled" fallback={<p>Timesheet</p>}><p>Housekeeping board</p></FeatureRoute>
                    } />
                </Routes>
            </MemoryRouter>
        )
        expect(await screen.findByText('Timesheet')).toBeInTheDocument()
        expect(screen.queryByText('Housekeeping board')).not.toBeInTheDocument()
    })

    it('sends the visitor home when the flags can\'t be loaded', async () => {
        renderAt(Promise.reject(new Error('down')))
        expect(await screen.findByText('Home')).toBeInTheDocument()
    })

    it('shows nothing while the flags load', () => {
        renderAt(new Promise(() => {}))
        expect(screen.queryByText('Booking page')).not.toBeInTheDocument()
        expect(screen.queryByText('Home')).not.toBeInTheDocument()
    })
})

describe('WelcomeGate', () => {
    afterEach(() => vi.useRealTimers())

    it('shows the redesigned page when it is turned on, passing whether booking is on', async () => {
        getFeatureFlags.mockReturnValue(flagsResponse({ welcomePageEnabled: true, onlineBookingEnabled: false }))
        render(<WelcomeGate />)
        expect(await screen.findByText('Redesigned welcome (booking off)')).toBeInTheDocument()
    })

    it('shows the current page while the redesign is off', async () => {
        getFeatureFlags.mockReturnValue(flagsResponse({ welcomePageEnabled: false }))
        render(<WelcomeGate />)
        expect(await screen.findByText('Classic welcome')).toBeInTheDocument()
    })

    it('shows the current page when the server can\'t be reached', async () => {
        getFeatureFlags.mockRejectedValue(new Error('down'))
        render(<WelcomeGate />)
        expect(await screen.findByText('Classic welcome')).toBeInTheDocument()
    })

    it('shows the current page if the server is slow, and keeps it once the answer arrives', async () => {
        vi.useFakeTimers()
        let answer
        getFeatureFlags.mockReturnValue(new Promise(resolve => { answer = resolve }))
        render(<WelcomeGate />)

        expect(screen.queryByText('Classic welcome')).not.toBeInTheDocument()
        await act(async () => { vi.advanceTimersByTime(WELCOME_FALLBACK_MS) })
        expect(screen.getByText('Classic welcome')).toBeInTheDocument()

        await act(async () => { answer({ data: { welcomePageEnabled: true } }) })
        expect(screen.getByText('Classic welcome')).toBeInTheDocument()
        expect(screen.queryByText(/Redesigned welcome/)).not.toBeInTheDocument()
    })
})
