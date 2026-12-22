package com.staydesk.reservation.pricing;

import com.staydesk.exception.RateNotFoundException;
import com.staydesk.model.Guest;
import com.staydesk.model.Rate;
import com.staydesk.model.RateOverride;
import com.staydesk.repository.GuestRepository;
import com.staydesk.repository.RateOverrideRepository;
import com.staydesk.repository.RateRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The pricing rules Staydesk used before the 3.0.0 rebuild, moved over unchanged from
 * ReservationService so the reservation core can be rebuilt without changing any prices. #504
 * replaces this class once the motel confirms how long stays should be priced.
 * <p>
 * Rules, highest priority first, applied night by night:
 * <ol>
 *     <li>Legacy guest: their own flat amount, split by their own legacy tier.</li>
 *     <li>Regular guest: the base rate for the stay's tier, ignoring overrides.</li>
 *     <li>A rate override covering that night: its amount, split by the stay's tier.</li>
 *     <li>Otherwise the base rate for the stay's tier.</li>
 * </ol>
 * The tier comes from the stay's length alone: 1-4 nights NIGHTLY, 5-6 nights WEEKLY_5,
 * 7+ nights WEEKLY_7. A tiered amount is a flat total spread evenly across the nights it covers,
 * using cumulative rounding so an exact 5- or 7-night stay totals exactly the stated rate.
 */
@Component
public class CurrentRulesStayPricing implements StayPricing {

    private final RateRepository rateRepository;
    private final RateOverrideRepository rateOverrideRepository;
    private final GuestRepository guestRepository;

    public CurrentRulesStayPricing(RateRepository rateRepository, RateOverrideRepository rateOverrideRepository,
                                   GuestRepository guestRepository) {
        this.rateRepository = rateRepository;
        this.rateOverrideRepository = rateOverrideRepository;
        this.guestRepository = guestRepository;
    }

    @Override
    public StayQuote quote(StayRequest stay) {
        Rate.RateType tier = tierForNights(stay.nights());

        Rate rate = rateRepository.findByRateTypeAndGuestCount(tier, stay.guestCount())
                                  .orElseThrow(RateNotFoundException::new);

        Optional<Guest> guest = stay.guestId() == null ? Optional.empty() : guestRepository.findById(stay.guestId());

        PricingInputs.LegacyRate legacy = guest.filter(Guest::legacyPricing)
                                               .filter(g -> g.legacyPricingAmount() != null)
                                               .map(g -> new PricingInputs.LegacyRate(g.legacyPricingAmount(), g.legacyRateType()))
                                               .orElse(null);

        boolean regularGuest = guest.map(Guest::regularGuest).orElse(false);

        List<RateOverride> overrides = rateOverrideRepository.findOverlapping(tier.name(), stay.guestCount(),
                stay.checkIn(), stay.checkOut(), null);

        return price(stay, new PricingInputs(rate.amount(), legacy, regularGuest, overrides));
    }

    /** The rules themselves: pure, no database access. */
    static StayQuote price(StayRequest stay, PricingInputs inputs) {
        Rate.RateType tier = tierForNights(stay.nights());
        List<NightCharge> nights = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;

        for (int i = 0; i < stay.nights(); i++) {
            LocalDate date = stay.checkIn().plusDays(i);
            NightCharge night = priceNight(date, i, tier, inputs);
            nights.add(night);
            total = total.add(night.amount());
        }

        return new StayQuote(tier, nights, total);
    }

    static Rate.RateType tierForNights(long nights) {
        if (nights >= 7) {
            return Rate.RateType.WEEKLY_7;
        } else if (nights >= 5) {
            return Rate.RateType.WEEKLY_5;
        }
        return Rate.RateType.NIGHTLY;
    }

    private static NightCharge priceNight(LocalDate date, int nightIndex, Rate.RateType tier, PricingInputs inputs) {
        if (inputs.legacy() != null) {
            // A missing legacy tier used to crash; treat it as nightly.
            Rate.RateType legacyTier = inputs.legacy().rateType() != null ? inputs.legacy().rateType() : Rate.RateType.NIGHTLY;
            return new NightCharge(date, tieredAmount(inputs.legacy().amount(), legacyTier, nightIndex), "LEGACY");
        }

        if (inputs.regularGuest()) {
            return new NightCharge(date, tieredAmount(inputs.baseRateAmount(), tier, nightIndex), "REGULAR");
        }

        return inputs.overrides().stream()
                     .filter(override -> !date.isBefore(override.startDate()) && date.isBefore(override.endDate()))
                     .findFirst()
                     .map(override -> new NightCharge(date, tieredAmount(override.amount(), tier, nightIndex),
                             "OVERRIDE:" + override.label()))
                     .orElseGet(() -> new NightCharge(date, tieredAmount(inputs.baseRateAmount(), tier, nightIndex), "BASE"));
    }

    /**
     * Splits a tiered flat total across the nights it covers: round the running total through this
     * night, then subtract the running total through the previous night. Rounding one per-night
     * amount and repeating it drifts: $362.70 / 7 = $51.81 x 7 = $362.67, three cents short.
     */
    static BigDecimal tieredAmount(BigDecimal amount, Rate.RateType rateType, long nightIndex) {
        int tierSize = switch (rateType) {
            case NIGHTLY -> 0;
            case WEEKLY_5 -> 5;
            case WEEKLY_7 -> 7;
        };

        if (tierSize == 0) {
            return amount;
        }

        BigDecimal throughThisNight = amount.multiply(BigDecimal.valueOf(nightIndex + 1))
                                            .divide(BigDecimal.valueOf(tierSize), 2, RoundingMode.HALF_UP);
        BigDecimal beforeThisNight = amount.multiply(BigDecimal.valueOf(nightIndex))
                                           .divide(BigDecimal.valueOf(tierSize), 2, RoundingMode.HALF_UP);

        return throughThisNight.subtract(beforeThisNight);
    }
}
