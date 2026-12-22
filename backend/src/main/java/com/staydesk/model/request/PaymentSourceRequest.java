package com.staydesk.model.request;

import com.staydesk.payment.PaymentSource;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import org.springframework.lang.Nullable;

/**
 * How a payment is being made, as sent by the client: {@code {"type": "CARD", "paymentMethodId": "..."}},
 * {@code {"type": "TERMINAL", "posDeviceId": 6}} (no device means record-only, when enabled), or
 * {@code {"type": "CARD_ON_FILE"}}.
 */
public record PaymentSourceRequest(@NotNull Type type, @Nullable String paymentMethodId, @Nullable Integer posDeviceId) {

    public enum Type {
        CARD, TERMINAL, CARD_ON_FILE
    }

    @AssertTrue(message = "A card payment needs a paymentMethodId")
    public boolean isComplete() {
        return type != Type.CARD || (paymentMethodId != null && !paymentMethodId.isBlank());
    }

    public PaymentSource toPaymentSource() {
        return switch (type) {
            case CARD -> new PaymentSource.Card(paymentMethodId);
            case TERMINAL -> new PaymentSource.Terminal(posDeviceId);
            case CARD_ON_FILE -> new PaymentSource.CardOnFile();
        };
    }
}
