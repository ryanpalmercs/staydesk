package com.staydesk.model.dto;

import org.springframework.lang.Nullable;

import java.math.BigDecimal;
import java.util.List;

/**
 * What adding these extras to a folio would cost, worked out the same way they're posted (#525).
 * {@code nights} is the stay's nights for a per-night extra, and null for a flat one.
 */
public record ExtrasQuote(List<Line> lines, BigDecimal total) {

    public record Line(int extraId, String name, int quantity, BigDecimal unitPrice, @Nullable Long nights,
                       BigDecimal subtotal, BigDecimal tax, BigDecimal total) {
    }
}
