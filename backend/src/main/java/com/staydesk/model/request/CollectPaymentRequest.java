package com.staydesk.model.request;

import com.staydesk.payment.PaymentSource;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.lang.Nullable;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * A payment toward what a stay owes (#355). {@code amount} defaults to the whole balance. A
 * terminal payment with no device falls back to record-only, as elsewhere; {@code OUTSIDE_SYSTEM}
 * is money taken somewhere the app can't see (cash, the standalone terminal) and only recorded.
 */
public record CollectPaymentRequest(@NotNull Method method, @Nullable String paymentMethodId, @Nullable Integer posDeviceId,
                                    @Nullable @Positive BigDecimal amount) {

    public enum Method {
        CARD, TERMINAL, CARD_ON_FILE, OUTSIDE_SYSTEM
    }

    @AssertTrue(message = "A card payment needs a paymentMethodId")
    public boolean isComplete() {
        return method != Method.CARD || (paymentMethodId != null && !paymentMethodId.isBlank());
    }

    /** How the payment is charged, or empty when it was paid outside the system. */
    public Optional<PaymentSource> paymentSource() {
        return switch (method) {
            case CARD -> Optional.of(new PaymentSource.Card(paymentMethodId));
            case TERMINAL -> Optional.of(new PaymentSource.Terminal(posDeviceId));
            case CARD_ON_FILE -> Optional.of(new PaymentSource.CardOnFile());
            case OUTSIDE_SYSTEM -> Optional.empty();
        };
    }
}
