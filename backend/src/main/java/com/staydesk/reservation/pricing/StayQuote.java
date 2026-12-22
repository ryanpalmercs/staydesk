package com.staydesk.reservation.pricing;

import com.staydesk.model.Rate;

import java.math.BigDecimal;
import java.util.List;

public record StayQuote(Rate.RateType tier, List<NightCharge> nights, BigDecimal total) {

    public StayQuote {
        nights = List.copyOf(nights);
    }
}
