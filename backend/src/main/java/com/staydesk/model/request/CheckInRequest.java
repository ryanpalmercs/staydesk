package com.staydesk.model.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.lang.Nullable;

/** {@code roomPayment} may be omitted when the room is already paid. */
public record CheckInRequest(int roomId, @NotNull @Valid PaymentSourceRequest incidentalsPayment,
                             @Nullable @Valid PaymentSourceRequest roomPayment) {
}
