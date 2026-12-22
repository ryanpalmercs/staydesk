package com.staydesk.model.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.lang.Nullable;

import java.time.LocalDate;

/**
 * An edit to a reservation: only the stay's facts. Status, timestamps, channel and rate tier are
 * never taken from a request. The approver fields are needed only when the edit lowers a paid
 * stay's total; anything else the client sends (it currently sends the whole reservation) is ignored.
 */
public record UpdateReservationRequest(@Nullable Integer guestId, @NotNull Integer roomTypeId, @NotNull LocalDate checkInDate,
                                       @NotNull LocalDate checkOutDate, @Positive int guestCount, @Nullable String specialRequests,
                                       @Nullable String approverUsername, @Nullable String approverPin) {
}
