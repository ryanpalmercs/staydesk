package com.staydesk.reservation.pricing;

import com.staydesk.model.Rate;
import com.staydesk.model.RateOverride;
import org.springframework.lang.Nullable;

import java.math.BigDecimal;
import java.util.List;

/**
 * Everything the pricing rules read, loaded ahead of time so the rules themselves are a pure
 * function: no database access, fully unit-testable.
 *
 * @param baseRateAmount the rate for the stay's tier and guest count
 * @param legacy         the guest's grandfathered rate, or null if they don't have one
 * @param regularGuest   regular guests pay the base tier rate and skip overrides
 * @param overrides      rate overrides for the stay's tier/guest count that overlap the stay
 */
public record PricingInputs(BigDecimal baseRateAmount, @Nullable LegacyRate legacy, boolean regularGuest,
                            List<RateOverride> overrides) {

    public PricingInputs {
        overrides = List.copyOf(overrides);
    }

    public record LegacyRate(BigDecimal amount, Rate.RateType rateType) {
    }
}
