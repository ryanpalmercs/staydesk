package com.staydesk.payment;

import org.springframework.lang.Nullable;

/**
 * How a payment is being made. Replaces the card/terminal method pairs (checkIn/checkInTerminal
 * and so on): there's one method per action, and this says how it's paid.
 */
public sealed interface PaymentSource {

    /** A card entered online or over the phone (an Accept.js token). */
    record Card(String paymentMethodId) implements PaymentSource {
    }

    /**
     * A card run on a front-desk terminal. With no device, it falls back to record-only (the card
     * is run on a standalone machine and only recorded here), when record-only mode is on.
     */
    record Terminal(@Nullable Integer posDeviceId) implements PaymentSource {
    }

    /** The card saved on the folio at check-in. */
    record CardOnFile() implements PaymentSource {
    }
}
