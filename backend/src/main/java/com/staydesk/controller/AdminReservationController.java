package com.staydesk.controller;

import com.staydesk.model.Reservation;
import com.staydesk.model.request.PaperStayRequest;
import com.staydesk.service.ReservationService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin-only entry points outside the normal booking flow. Locked down to ROLE_ADMIN via the
 * "/admin/**" rule in SecurityConfig.
 */
@RestController
@RequestMapping("/admin/reservations")
public class AdminReservationController {

    private final ReservationService reservationService;

    public AdminReservationController(ReservationService reservationService) {
        this.reservationService = reservationService;
    }

    /**
     * Enters a guest who checked in on paper and is still staying: checked in to their room, the
     * stay posted at the price charged on paper, and payment recorded as made outside the system.
     */
    @PostMapping("/paper-stay")
    public ResponseEntity<Reservation> recordPaperStay(@Valid @RequestBody PaperStayRequest request) {
        return ResponseEntity.ok(reservationService.recordPaperStay(request));
    }
}
