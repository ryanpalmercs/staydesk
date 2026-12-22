package com.staydesk.reservation.pricing;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * What one night of a stay costs and why. {@code basis} is BASE, REGULAR, LEGACY, or
 * OVERRIDE:&lt;label&gt;.
 */
public record NightCharge(LocalDate date, BigDecimal amount, String basis) {
}
