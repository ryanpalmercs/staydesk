package com.staydesk.model.dto;

import com.staydesk.reservation.pricing.NightCharge;

import java.math.BigDecimal;
import java.util.List;

/**
 * An estimate for a stay. {@code nights} says what each night costs and why (BASE, REGULAR, LEGACY
 * or OVERRIDE:&lt;label&gt;), so staff can see how a total was reached; it's empty for estimates
 * that aren't a whole stay, such as an extension's charge.
 */
public record ReservationEstimateResponse(BigDecimal subtotal, BigDecimal tax, BigDecimal total, List<NightCharge> nights) {

    public ReservationEstimateResponse {
        nights = nights == null ? List.of() : List.copyOf(nights);
    }

    public ReservationEstimateResponse(BigDecimal subtotal, BigDecimal tax, BigDecimal total) {
        this(subtotal, tax, total, List.of());
    }
}
