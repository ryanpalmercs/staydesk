package com.staydesk.model.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

public record ShortenStayRequest(@NotNull LocalDate checkOutDate, @NotBlank String approverUsername,
                                 @NotBlank String approverPin) {
}
