import { render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

vi.mock('../api/publicBookingApi', () => ({
    getRoomTypes: vi.fn(() => Promise.resolve({ data: [{ id: 1, name: 'Queen', petFriendly: false }] })),
    getRates: vi.fn(() => Promise.resolve({ data: [] }))
}))
vi.mock('../components/BookingSearchWidget', () => ({ default: () => <p>Search widget</p> }))

import WelcomePage from './WelcomePage'

describe('WelcomePage', () => {
    it('offers online booking when it is on', async () => {
        render(<WelcomePage onlineBookingEnabled />)
        expect(await screen.findByText('Queen')).toBeInTheDocument()
        expect(screen.getByText('Search widget')).toBeInTheDocument()
        expect(screen.getAllByRole('link', { name: /Check availability/ }).length).toBeGreaterThan(0)
    })

    it('points guests to the phone, with no booking links, while online booking is off', async () => {
        render(<WelcomePage />)
        expect(await screen.findByText('Queen')).toBeInTheDocument()
        expect(screen.queryByText('Search widget')).not.toBeInTheDocument()
        expect(screen.queryByRole('link', { name: /Check availability/ })).not.toBeInTheDocument()
        expect(screen.queryByText('Ready to book your stay?')).not.toBeInTheDocument()
        expect(document.querySelector('a[href="/book"]')).toBeNull()
        expect(screen.getByRole('link', { name: 'Call (660) 258-7257' })).toBeInTheDocument()
    })
})
