package com.staydesk.model.dto;

import java.math.BigDecimal;

/**
 * Where a stay's money stands: the folio's total, what's been paid toward it, and what's still
 * owed. {@code hasCardOnFile} says whether there's a real saved card that can be charged.
 */
public record StayBalance(BigDecimal total, BigDecimal paid, BigDecimal owed, boolean hasCardOnFile) {
}
