package com.staydesk.reservation.pricing;

/**
 * The only place a stay's price is decided. Everything that posts room charges or shows an estimate
 * goes through this interface, so the pricing rules can be replaced in one spot (#504).
 */
public interface StayPricing {

    StayQuote quote(StayRequest stay);
}
