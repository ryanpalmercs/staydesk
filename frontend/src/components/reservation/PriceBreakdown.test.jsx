import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import PriceBreakdown, { basisLabel, groupNights } from './PriceBreakdown'

describe('PriceBreakdown', () => {
    it('groups consecutive nights with the same price and reason', () => {
        const nights = [
            { amount: 60, basis: 'BASE' }, { amount: 60, basis: 'BASE' },
            { amount: 90, basis: 'OVERRIDE:Fair week' }, { amount: 60, basis: 'BASE' }
        ]
        expect(groupNights(nights)).toEqual([
            { amount: 60, basis: 'BASE', count: 2 },
            { amount: 90, basis: 'OVERRIDE:Fair week', count: 1 },
            { amount: 60, basis: 'BASE', count: 1 }
        ])
    })

    it('names each reason in plain words', () => {
        expect(basisLabel('BASE')).toBe('Standard rate')
        expect(basisLabel('REGULAR')).toBe('Regular guest rate')
        expect(basisLabel('LEGACY')).toBe('Grandfathered rate')
        expect(basisLabel('OVERRIDE:Fair week')).toBe('Fair week')
    })

    it('shows one line per group', () => {
        render(<PriceBreakdown nights={[{ amount: 51.81, basis: 'BASE' }, { amount: 51.82, basis: 'BASE' }, { amount: 90, basis: 'OVERRIDE:Holiday' }]} />)
        expect(screen.getByText('1 night × $51.81 — Standard rate')).toBeInTheDocument()
        expect(screen.getByText('1 night × $90.00 — Holiday')).toBeInTheDocument()
    })

    it('shows nothing without nights', () => {
        const { container } = render(<PriceBreakdown nights={[]} />)
        expect(container).toBeEmptyDOMElement()
    })
})
