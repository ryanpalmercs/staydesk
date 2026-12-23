package com.staydesk.controller;

import com.staydesk.audit.AuditEntry;
import com.staydesk.audit.AuditService;
import com.staydesk.reservation.ReservationLifecycle;
import com.staydesk.reservation.RoomAssignment;
import com.staydesk.exception.AlreadyCheckedOutException;
import com.staydesk.exception.CannotCancelException;
import com.staydesk.exception.DateConflictException;
import com.staydesk.exception.ExtraNotFoundException;
import com.staydesk.exception.FolioNotFoundException;
import com.staydesk.exception.InvalidReservationException;
import com.staydesk.exception.RateNotFoundException;
import com.staydesk.exception.ReservationNotFoundException;
import com.staydesk.exception.RoomNotFoundException;
import com.staydesk.exception.RoomTypeNotFoundException;
import com.staydesk.exception.RoomTypeUnavailableException;
import com.staydesk.model.Rate;
import com.staydesk.model.Reservation;
import com.staydesk.model.Room;
import com.staydesk.model.dto.CheckInEstimateResponse;
import com.staydesk.model.dto.CheckInResult;
import com.staydesk.model.dto.ExtendStayResult;
import com.staydesk.model.dto.ShortenStayResult;
import com.staydesk.model.dto.StayBalance;
import com.staydesk.model.dto.ReservationEstimateResponse;
import com.staydesk.model.request.AssignRoomRequest;
import com.staydesk.model.request.CheckInRequest;
import com.staydesk.model.request.CollectPaymentRequest;
import com.staydesk.model.request.CreateMultiRoomReservationRequest;
import com.staydesk.model.request.CreateReservationRequest;
import com.staydesk.model.request.ExtendStayRequest;
import com.staydesk.model.request.ShortenStayRequest;
import com.staydesk.model.request.UpdateReservationRequest;
import com.staydesk.model.request.MoveRoomRequest;
import com.staydesk.model.request.PayFullStayRequest;
import com.staydesk.model.request.ReservationEstimateRequest;
import com.staydesk.repository.ReservationRepository;
import com.staydesk.service.ReservationService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/reservations")
public class ReservationController {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReservationController.class);

    private final ReservationRepository reservationRepository;
    private final ReservationService reservationService;
    private final ReservationLifecycle reservationLifecycle;
    private final RoomAssignment roomAssignment;
    private final AuditService auditService;

    public ReservationController(ReservationRepository reservationRepository, ReservationService reservationService,
                                 ReservationLifecycle reservationLifecycle, RoomAssignment roomAssignment, AuditService auditService) {
        this.reservationRepository = reservationRepository;
        this.reservationService = reservationService;
        this.reservationLifecycle = reservationLifecycle;
        this.roomAssignment = roomAssignment;
        this.auditService = auditService;
    }

    @GetMapping
    public List<Reservation> getReservations() {
        LOGGER.info("Getting all reservations");
        return reservationRepository.findAll();
    }

    /** Booked or checked-in reservations whose folio still owes money (#355). */
    @GetMapping("/owing")
    public List<Reservation> getOwing() {
        return reservationRepository.findOwing();
    }

    /** What the stay totals, what's been paid, and what's still owed (#355). */
    @GetMapping("{id}/balance")
    public StayBalance getBalance(@PathVariable Integer id) {
        return reservationService.balance(id);
    }

    /** A payment toward what the stay owes: all of it, or part when an amount is given (#355). */
    @PostMapping("{id}/collect-payment")
    public StayBalance collectPayment(@PathVariable Integer id, @Valid @RequestBody CollectPaymentRequest request) {
        LOGGER.info("Collecting a {} payment toward reservation {}", request.method(), id);
        return reservationService.collectPayment(id, request.paymentSource(), request.amount());
    }

    /** Who did what to this reservation and its folio, oldest first (#507). */
    @GetMapping("{id}/history")
    public ResponseEntity<List<AuditEntry>> getHistory(@PathVariable Integer id) {
        return reservationRepository.findById(id)
                                    .map(r -> ResponseEntity.ok(auditService.historyForReservation(r.id(), r.folioId())))
                                    .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("{id}")
    public ResponseEntity<Reservation> getReservation(@PathVariable Integer id) {
        LOGGER.info("Getting reservation with id {}", id);

        return reservationRepository.findById(id)
                                    .map(ResponseEntity::ok)
                                    .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping
    public ResponseEntity<Reservation> createReservation(@RequestBody CreateReservationRequest request) {
        LOGGER.info("Creating reservation {}", request);

        try {
            Reservation savedReservation = reservationService.createReservation(
                    new Reservation(0, 0, request.guestId(), null, request.roomTypeId(), request.checkInDate(),
                            request.checkOutDate(), Reservation.ReservationStatus.CONFIRMED, null,
                            null, request.rateType(), request.guestCount(), request.channel(), false, LocalDateTime.now(), LocalDateTime.now(), null, null),
                    request.roomPaymentMethodId(), request.extras());
            URI location = URI.create("/reservations/" + savedReservation.id());
            return ResponseEntity.created(location).body(savedReservation);
        } catch (RoomTypeNotFoundException | RateNotFoundException | ExtraNotFoundException e) {
            return ResponseEntity.notFound().build();
        } catch (RoomTypeUnavailableException | DateConflictException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    @PostMapping("/multi")
    public ResponseEntity<List<Reservation>> createMultiRoomReservation(@RequestBody CreateMultiRoomReservationRequest request) {
        LOGGER.info("Creating multi-room reservation for guest {}", request.guestId());

        try {
            List<Reservation> savedReservations = reservationService.createMultiRoomReservation(
                    request.guestId(), request.rooms(), request.checkInDate(), request.checkOutDate(),
                    request.rateType(), request.guestCount(), request.channel(), request.roomPaymentMethodId());
            return ResponseEntity.ok(savedReservations);
        } catch (RoomTypeNotFoundException | RateNotFoundException e) {
            return ResponseEntity.notFound().build();
        } catch (RoomTypeUnavailableException | DateConflictException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    @PutMapping("{id}")
    public ResponseEntity<Reservation> updateReservation(@PathVariable Integer id, @Valid @RequestBody UpdateReservationRequest request,
                                                         @AuthenticationPrincipal Jwt jwt) {
        LOGGER.info("Updating reservation {}", id);

        Reservation changes = new Reservation(id, 0, request.guestId(), null, request.roomTypeId(), request.checkInDate(),
                request.checkOutDate(), null, null, null, null, request.guestCount(), null, false, null, null, null,
                request.specialRequests());

        try {
            return ResponseEntity.ok(reservationService.updateReservation(id, changes, UUID.fromString(jwt.getSubject()),
                    request.approverUsername(), request.approverPin()));
        } catch (ReservationNotFoundException | RoomTypeNotFoundException e) {
            return ResponseEntity.notFound().build();
        } catch (DateConflictException | RoomTypeUnavailableException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    @DeleteMapping("{id}")
    public ResponseEntity<Void> deleteReservation(@PathVariable Integer id) {
        LOGGER.info("Deleting reservation with id {}", id);

        try {
            reservationService.deleteReservation(id);
            return ResponseEntity.noContent().build();
        } catch (ReservationNotFoundException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping("{id}/available-rooms")
    public ResponseEntity<List<Room>> getAvailableRoomsForCheckIn(@PathVariable Integer id) {
        LOGGER.info("Getting available rooms for check-in of reservation {}", id);

        try {
            return ResponseEntity.ok(reservationService.getAvailableRoomsForCheckIn(id));
        } catch (ReservationNotFoundException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @PutMapping("{id}/room")
    public ResponseEntity<Reservation> assignRoom(@PathVariable Integer id, @RequestBody AssignRoomRequest request) {
        LOGGER.info("Assigning room {} to reservation {}", request.roomId(), id);

        // Errors carry a reason staff can act on; the global handler returns it.
        return ResponseEntity.ok(roomAssignment.assign(id, request.roomId()));
    }

    @PutMapping("{id}/move-room")
    public ResponseEntity<Reservation> moveRoom(@PathVariable Integer id, @RequestBody MoveRoomRequest request) {
        LOGGER.info("Moving reservation {} to room {}", id, request.roomId());

        // Errors carry a reason staff can act on; the global handler returns it.
        return ResponseEntity.ok(roomAssignment.assign(id, request.roomId()));
    }

    @PostMapping("{id}/check-in")
    public ResponseEntity<CheckInResult> checkIn(@PathVariable Integer id, @Valid @RequestBody CheckInRequest request) {
        LOGGER.info("Checking reservation in with id {}", id);

        // Errors (no room free, already checked in, card declined, unknown terminal) are returned with
        // their reason by the global handler.
        return ResponseEntity.ok(reservationLifecycle.checkIn(id, request.roomId(), request.incidentalsPayment().toPaymentSource(),
                request.roomPayment() == null ? null : request.roomPayment().toPaymentSource()));
    }

    @PostMapping("{id}/pay-full-stay")
    public ResponseEntity<Reservation> payFullStayNow(@PathVariable int id, @Valid @RequestBody PayFullStayRequest request) {
        LOGGER.info("Charging full stay now for reservation with id {}", id);
        return ResponseEntity.ok(reservationService.payFullStayNow(id, request.payment().toPaymentSource()));
    }

    @PostMapping("{id}/check-out")
    public ResponseEntity<Reservation> checkOut(@PathVariable Integer id) {
        LOGGER.info("Checking reservation out with id {}", id);

        try {
            return ResponseEntity.ok(reservationLifecycle.checkOut(id));
        } catch (ReservationNotFoundException | RoomNotFoundException | FolioNotFoundException |
                 RateNotFoundException e) {
            return ResponseEntity.notFound().build();
        } catch (AlreadyCheckedOutException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        } catch (InvalidReservationException e) {
            return ResponseEntity.badRequest().build();
        } catch (Exception e) {
            LOGGER.error("An error occurred while checking reservation out with id {}", id, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @GetMapping("{id}/check-in-estimate")
    public ResponseEntity<CheckInEstimateResponse> getCheckInEstimate(@PathVariable Integer id) {
        try {
            return ResponseEntity.ok(reservationService.estimateCheckInCharge(id));
        } catch (RateNotFoundException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping("{id}/extend-stay-estimate")
    public ResponseEntity<ReservationEstimateResponse> getExtendStayEstimate(@PathVariable Integer id,
                                                                              @RequestParam LocalDate newCheckOutDate) {
        try {
            return ResponseEntity.ok(reservationLifecycle.estimateExtendStayCharge(id, newCheckOutDate));
        } catch (RateNotFoundException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @PostMapping("{id}/extend")
    public ResponseEntity<ExtendStayResult> extendStay(@PathVariable Integer id, @Valid @RequestBody ExtendStayRequest request) {
        LOGGER.info("Extending reservation {} to check out {}", id, request.checkOutDate());

        return ResponseEntity.ok(reservationLifecycle.extendStay(id, request.checkOutDate(), request.payment().toPaymentSource()));
    }

    @PostMapping("{id}/shorten")
    public ResponseEntity<ShortenStayResult> shortenStay(@PathVariable Integer id, @Valid @RequestBody ShortenStayRequest request,
                                                         @AuthenticationPrincipal Jwt jwt) {
        LOGGER.info("Shortening reservation {} to check out {} with manager approval from {}", id, request.checkOutDate(),
                request.approverUsername());

        return ResponseEntity.ok(reservationLifecycle.shortenStay(id, request.checkOutDate(), UUID.fromString(jwt.getSubject()),
                request.approverUsername(), request.approverPin()));
    }

    @PostMapping("{id}/cancel")
    public ResponseEntity<Reservation> cancelReservation(@PathVariable Integer id) {
        LOGGER.info("Canceling reservation with id {}", id);

        try {
            return ResponseEntity.ok(reservationLifecycle.cancelReservation(id));
        } catch (ReservationNotFoundException e) {
            return ResponseEntity.notFound().build();
        } catch (CannotCancelException e) {
            return ResponseEntity.badRequest().build();
        } catch (Exception e) {
            LOGGER.error("An error occurred while canceling reservation with id {}", id, e);
            return ResponseEntity.internalServerError().build();
        }
    }

    @PostMapping("{id}/legal-hold")
    public ResponseEntity<Reservation> setLegalHold(@PathVariable Integer id) {
        LOGGER.info("Placing legal hold on reservation {}", id);

        try {
            return ResponseEntity.ok(reservationService.setLegalHold(id));
        } catch (ReservationNotFoundException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @DeleteMapping("{id}/legal-hold")
    public ResponseEntity<Reservation> clearLegalHold(@PathVariable Integer id) {
        LOGGER.info("Clearing legal hold on reservation {}", id);

        try {
            return ResponseEntity.ok(reservationService.clearLegalHold(id));
        } catch (ReservationNotFoundException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping("/estimate")
    public ResponseEntity<ReservationEstimateResponse> getEstimate(@RequestParam Rate.RateType rateType,
                                                                   @RequestParam int guestCount,
                                                                   @RequestParam LocalDate checkInDate,
                                                                   @RequestParam LocalDate checkOutDate,
                                                                   @RequestParam(required = false) Integer guestId) {
        LOGGER.info("Estimating total for rateType={} guestCount={} {} to {}", rateType, guestCount, checkInDate, checkOutDate);

        try {
            return ResponseEntity.ok(reservationService.estimateTotal(rateType, guestCount, checkInDate, checkOutDate, guestId));
        } catch (RateNotFoundException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @PostMapping("/estimate")
    public ResponseEntity<ReservationEstimateResponse> getEstimateWithExtras(@RequestBody ReservationEstimateRequest request) {
        LOGGER.info("Estimating total with extras for rateType={} guestCount={} {} to {}",
                request.rateType(), request.guestCount(), request.checkInDate(), request.checkOutDate());

        try {
            return ResponseEntity.ok(reservationService.estimateTotalWithExtras(request.rateType(), request.guestCount(),
                    request.checkInDate(), request.checkOutDate(), request.guestId(), request.extras()));
        } catch (RateNotFoundException | ExtraNotFoundException e) {
            return ResponseEntity.notFound().build();
        }
    }
}
