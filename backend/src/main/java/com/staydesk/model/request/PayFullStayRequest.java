package com.staydesk.model.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

public record PayFullStayRequest(@NotNull @Valid PaymentSourceRequest payment) {
}
