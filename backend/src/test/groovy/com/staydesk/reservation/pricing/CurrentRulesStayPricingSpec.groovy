package com.staydesk.reservation.pricing

import com.staydesk.exception.RateNotFoundException
import com.staydesk.model.EncryptedString
import com.staydesk.model.Guest
import com.staydesk.model.Rate
import com.staydesk.model.RateOverride
import com.staydesk.repository.GuestRepository
import com.staydesk.repository.RateOverrideRepository
import com.staydesk.repository.RateRepository
import spock.lang.Specification
import spock.lang.Unroll

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Pins the pre-3.0.0 pricing rules exactly, so moving them out of ReservationService changes no prices.
 */
class CurrentRulesStayPricingSpec extends Specification {

    static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1)
    static final BigDecimal NIGHTLY = 60.00
    static final BigDecimal WEEKLY_5 = 250.00
    static final BigDecimal WEEKLY_7 = 362.70

    RateRepository rateRepository = Mock()
    RateOverrideRepository rateOverrideRepository = Mock()
    GuestRepository guestRepository = Mock()

    CurrentRulesStayPricing pricing = new CurrentRulesStayPricing(rateRepository, rateOverrideRepository, guestRepository)

    private static StayRequest stay(int nights, int guestCount = 1, Integer guestId = null) {
        new StayRequest(DEC_1, DEC_1.plusDays(nights), guestCount, 1, guestId)
    }

    private static PricingInputs base(BigDecimal amount) {
        new PricingInputs(amount, null, false, [])
    }

    private static RateOverride override(LocalDate start, LocalDate end, BigDecimal amount, String label = "Holiday") {
        new RateOverride(1, "NIGHTLY", 1, start, end, amount, label, LocalDateTime.now(), LocalDateTime.now())
    }

    private static Rate rate(Rate.RateType type, int guestCount, BigDecimal amount) {
        new Rate(1, type.name(), guestCount, amount, LocalDateTime.now(), LocalDateTime.now())
    }

    private static Guest guest(boolean regular, BigDecimal legacyAmount = null, Rate.RateType legacyType = Rate.RateType.NIGHTLY) {
        new Guest(7, new EncryptedString("Pat"), new EncryptedString("Lee"), null, null, new EncryptedString("5551234567"),
                null, false, false, null, null, null, false, legacyAmount != null, legacyAmount, legacyType, regular,
                Guest.GuestType.INDIVIDUAL, "", LocalDateTime.now(), LocalDateTime.now())
    }

    @Unroll
    def "a #nights-night stay is in the #tier tier"() {
        expect:
        CurrentRulesStayPricing.tierForNights(nights) == tier

        where:
        nights | tier
        1      | Rate.RateType.NIGHTLY
        4      | Rate.RateType.NIGHTLY
        5      | Rate.RateType.WEEKLY_5
        6      | Rate.RateType.WEEKLY_5
        7      | Rate.RateType.WEEKLY_7
        30     | Rate.RateType.WEEKLY_7
    }

    def "a 3-night stay costs 3 times the nightly rate"() {
        when:
        def quote = CurrentRulesStayPricing.price(stay(3), base(NIGHTLY))

        then:
        quote.tier() == Rate.RateType.NIGHTLY
        quote.total() == 180.00
        quote.nights()*.amount() == [60.00, 60.00, 60.00]
        quote.nights()*.basis() == ["BASE", "BASE", "BASE"]
        quote.nights()*.date() == [DEC_1, DEC_1.plusDays(1), DEC_1.plusDays(2)]
    }

    def "an exact 5-night stay costs exactly the 5-night rate"() {
        expect:
        CurrentRulesStayPricing.price(stay(5), base(WEEKLY_5)).total() == 250.00
    }

    def "a 6-night stay costs 6/5 of the 5-night rate"() {
        expect:
        CurrentRulesStayPricing.price(stay(6), base(WEEKLY_5)).total() == 300.00
    }

    def "an exact 7-night stay costs exactly the weekly rate, not 7 rounded nights"() {
        when:
        def quote = CurrentRulesStayPricing.price(stay(7), base(WEEKLY_7))

        then: "51.81 x 7 would be 362.67"
        quote.total() == 362.70
        quote.nights()*.amount() == [51.81, 51.82, 51.81, 51.82, 51.81, 51.82, 51.81]
    }

    def "an 11-night stay costs 11/7 of the weekly rate with cumulative rounding"() {
        expect:
        CurrentRulesStayPricing.price(stay(11), base(WEEKLY_7)).total() == 569.96
    }

    def "an override changes only the nights it covers"() {
        given:
        def inputs = new PricingInputs(NIGHTLY, null, false, [override(DEC_1.plusDays(1), DEC_1.plusDays(2), 90.00)])

        when:
        def quote = CurrentRulesStayPricing.price(stay(3), inputs)

        then:
        quote.nights()*.amount() == [60.00, 90.00, 60.00]
        quote.nights()*.basis() == ["BASE", "OVERRIDE:Holiday", "BASE"]
        quote.total() == 210.00
    }

    def "an override's end date is the day pricing returns to normal"() {
        given:
        def inputs = new PricingInputs(NIGHTLY, null, false, [override(DEC_1, DEC_1.plusDays(1), 90.00)])

        expect:
        CurrentRulesStayPricing.price(stay(2), inputs).nights()*.amount() == [90.00, 60.00]
    }

    def "an override amount is split by the stay's tier"() {
        given: "a 7-night stay where an override's weekly amount covers every night"
        def inputs = new PricingInputs(WEEKLY_7, null, false, [override(DEC_1, DEC_1.plusDays(7), 420.00)])

        expect:
        CurrentRulesStayPricing.price(stay(7), inputs).total() == 420.00
    }

    def "a regular guest pays the base tier rate and ignores overrides"() {
        given:
        def inputs = new PricingInputs(NIGHTLY, null, true, [override(DEC_1, DEC_1.plusDays(3), 90.00)])

        when:
        def quote = CurrentRulesStayPricing.price(stay(3), inputs)

        then:
        quote.total() == 180.00
        quote.nights()*.basis() == ["REGULAR", "REGULAR", "REGULAR"]
    }

    def "a legacy guest pays their own amount split by their own tier, even on a short stay"() {
        given: "a legacy weekly amount of 300.00 on a 2-night stay"
        def inputs = new PricingInputs(NIGHTLY, new PricingInputs.LegacyRate(300.00, Rate.RateType.WEEKLY_7), false,
                [override(DEC_1, DEC_1.plusDays(2), 90.00)])

        when:
        def quote = CurrentRulesStayPricing.price(stay(2), inputs)

        then: "2/7 of 300.00, and the override doesn't apply"
        quote.nights()*.amount() == [42.86, 42.85]
        quote.total() == 85.71
        quote.nights()*.basis() == ["LEGACY", "LEGACY"]
    }

    def "a legacy rate beats regular-guest pricing"() {
        given:
        def inputs = new PricingInputs(NIGHTLY, new PricingInputs.LegacyRate(45.00, Rate.RateType.NIGHTLY), true, [])

        expect:
        CurrentRulesStayPricing.price(stay(2), inputs).total() == 90.00
    }

    def "a legacy rate with no tier is treated as nightly"() {
        given:
        def inputs = new PricingInputs(NIGHTLY, new PricingInputs.LegacyRate(45.00, null), false, [])

        expect:
        CurrentRulesStayPricing.price(stay(2), inputs).total() == 90.00
    }

    def "quote looks up the rate for the tier derived from the nights and the guest count"() {
        when:
        def quote = pricing.quote(stay(8, 2))

        then:
        1 * rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 2) >> Optional.of(rate(Rate.RateType.WEEKLY_7, 2, 420.00))
        1 * rateOverrideRepository.findOverlapping("WEEKLY_7", 2, DEC_1, DEC_1.plusDays(8), null) >> []
        0 * guestRepository._
        quote.tier() == Rate.RateType.WEEKLY_7
        quote.total() == 480.00
    }

    def "quote applies the guest's regular and legacy pricing"() {
        given:
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate(Rate.RateType.NIGHTLY, 1, NIGHTLY))
        rateOverrideRepository.findOverlapping(*_) >> [override(DEC_1, DEC_1.plusDays(3), 90.00)]
        guestRepository.findById(7) >> Optional.of(guest(true))

        expect: "the 90.00 override is ignored"
        pricing.quote(stay(3, 1, 7)).total() == 180.00
    }

    def "quote uses a legacy guest's own amount"() {
        given:
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate(Rate.RateType.NIGHTLY, 1, NIGHTLY))
        rateOverrideRepository.findOverlapping(*_) >> []
        guestRepository.findById(7) >> Optional.of(guest(false, 45.00))

        expect:
        pricing.quote(stay(2, 1, 7)).total() == 90.00
    }

    def "quote fails when no rate exists for the tier and guest count"() {
        given:
        rateRepository.findByRateTypeAndGuestCount(_, _) >> Optional.empty()

        when:
        pricing.quote(stay(3, 4))

        then:
        thrown(RateNotFoundException)
    }

    def "a stay must be at least one night"() {
        when:
        new StayRequest(DEC_1, DEC_1, 1, 1, null)

        then:
        thrown(IllegalArgumentException)
    }
}
