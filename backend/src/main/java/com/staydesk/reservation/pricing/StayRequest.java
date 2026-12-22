package com.staydesk.reservation.pricing;

import com.staydesk.model.Reservation;
import org.springframework.lang.Nullable;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * The facts of a stay that pricing depends on. The rate tier isn't here: it's always derived from
 * the number of nights, never supplied by a caller.
 */
public record StayRequest(LocalDate checkIn, LocalDate checkOut, int guestCount, int roomTypeId,
                          @Nullable Integer guestId) {

    public StayRequest {
        if (!checkOut.isAfter(checkIn)) {
            throw new IllegalArgumentException("checkOut must be after checkIn");
        }
    }

    public static StayRequest of(Reservation reservation) {
        return new StayRequest(reservation.checkInDate(), reservation.checkOutDate(), reservation.guestCount(),
                reservation.roomTypeId(), reservation.guestId());
    }

    public long nights() {
        return ChronoUnit.DAYS.between(checkIn, checkOut);
    }
}
