package com.staydesk.model.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

/** Paid with the card on file or a terminal. */
public record ExtendStayRequest(@NotNull LocalDate checkOutDate, @NotNull @Valid PaymentSourceRequest payment) {
}
