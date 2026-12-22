package com.staydesk.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.lang.Nullable;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Table("folio_items")
public record FolioItem(@Id int id, int folioId, String description, BigDecimal amount, FolioItemType type,
                        @Nullable Integer extraId, @Nullable Integer quantity,
                        LocalDateTime createdAt, LocalDateTime updatedAt,
                        // Which reservation a line belongs to. Multi-room bookings share one folio, so
                        // repricing one room must not touch another room's lines. Null on lines posted
                        // before 3.0.0 and on folio-level charges.
                        @Nullable Integer reservationId) {

    public enum FolioItemType {
        CHARGE, TAX, PAYMENT, ADJUSTMENT
    }
}
