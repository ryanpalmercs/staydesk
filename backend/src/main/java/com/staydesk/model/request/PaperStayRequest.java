package com.staydesk.model.request;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A guest who checked in on paper and is still staying, entered so the system matches reality.
 * {@code paperTotal} is what they were charged on paper; leave it out to use the system's price.
 * {@code amountPaid} is required for {@link Payment#PARTIAL} and ignored otherwise.
 */
public record PaperStayRequest(@NotNull @Positive Integer guestId,
                               @NotNull @Positive Integer roomId,
                               @NotNull LocalDate checkInDate,
                               @NotNull LocalDate checkOutDate,
                               @Min(1) @Max(6) int guestCount,
                               @PositiveOrZero BigDecimal paperTotal,
                               @NotNull Payment payment,
                               @Positive BigDecimal amountPaid) {

    public enum Payment {
        /** Paid in full outside the system. */
        PAID_IN_FULL,
        /** Nothing paid yet; the balance is collected later with Settle Stay. */
        UNPAID,
        /** Part paid outside the system; the rest is collected later. */
        PARTIAL
    }

    @AssertTrue(message = "Enter how much was paid for a partly paid stay.")
    public boolean isAmountPaidGivenWhenPartial() {
        return payment != Payment.PARTIAL || amountPaid != null;
    }
}
