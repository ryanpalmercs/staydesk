package com.staydesk.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.lang.Nullable;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Table("manager_approvals")
public record ManagerApprovalRecord(@Id int id, String action, @Nullable Integer reservationId, @Nullable Integer folioId,
                                    UUID requesterEmployeeId, UUID approverEmployeeId, @Nullable BigDecimal amount, @Nullable String details,
                                    LocalDateTime createdAt) {

    public static final String SHORTEN_STAY = "SHORTEN_STAY";
    public static final String LOWER_STAY_TOTAL = "LOWER_STAY_TOTAL";
}
