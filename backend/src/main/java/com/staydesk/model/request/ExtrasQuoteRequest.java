package com.staydesk.model.request;

import com.staydesk.service.FolioService;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** Extras picked for a stay that isn't booked yet, priced over its dates (#525). */
public record ExtrasQuoteRequest(@NotNull LocalDate checkInDate, @NotNull LocalDate checkOutDate,
                                 @NotNull List<FolioService.ExtraSelection> selections) {

    @AssertTrue(message = "Check-out must be after check-in")
    public boolean isRange() {
        return checkInDate == null || checkOutDate == null || checkOutDate.isAfter(checkInDate);
    }

    public long nights() {
        return ChronoUnit.DAYS.between(checkInDate, checkOutDate);
    }
}
