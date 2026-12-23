package com.staydesk.reservation;

import com.staydesk.audit.AuditAction;
import com.staydesk.audit.AuditEvent;
import com.staydesk.audit.AuditService;
import com.staydesk.exception.InvalidReservationException;
import com.staydesk.exception.NoRoomAvailableException;
import com.staydesk.exception.ReservationNotFoundException;
import com.staydesk.exception.RoomNotFoundException;
import com.staydesk.model.Reservation;
import com.staydesk.model.Room;
import com.staydesk.repository.GuestRepository;
import com.staydesk.repository.ReservationRepository;
import com.staydesk.repository.RoomRepository;
import com.staydesk.service.EmailService;
import com.staydesk.service.LockPasscodeService;
import com.staydesk.service.SmsService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;

/**
 * Puts a guest in a specific room: assigning one to a booked guest ahead of check-in, or moving a
 * checked-in guest (a flooded room, a broken heater). Replaces the separate assignRoom and
 * moveRoom. Every refusal says why, in words staff can act on.
 * <p>
 * The folio isn't touched: today's prices don't depend on room type, and a moved guest keeps what
 * they agreed to pay.
 */
@Service
public class RoomAssignment {

    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("MMM d", Locale.US);

    private final ReservationRepository reservationRepository;
    private final RoomRepository roomRepository;
    private final LockPasscodeService lockPasscodeService;
    private final GuestRepository guestRepository;
    private final SmsService smsService;
    private final EmailService emailService;
    private final Clock clock;
    private final AuditService auditService;

    public RoomAssignment(ReservationRepository reservationRepository, RoomRepository roomRepository,
                          LockPasscodeService lockPasscodeService, GuestRepository guestRepository, SmsService smsService,
                          EmailService emailService, Clock clock, AuditService auditService) {
        this.reservationRepository = reservationRepository;
        this.roomRepository = roomRepository;
        this.lockPasscodeService = lockPasscodeService;
        this.guestRepository = guestRepository;
        this.smsService = smsService;
        this.emailService = emailService;
        this.clock = clock;
        this.auditService = auditService;
    }

    /**
     * Gives the reservation room {@code roomId}, of any type; the reservation takes on that room's
     * type. A booked guest needs the room free for their whole stay. A checked-in guest needs it
     * free from today to checkout (or just tonight, if they're past their checkout date); their old
     * door code is revoked and a new one issued and sent, as at check-in.
     */
    @Transactional
    public Reservation assign(int reservationId, int roomId) {
        Reservation reservation = reservationRepository.findById(reservationId)
                                                       .orElseThrow(ReservationNotFoundException::new);

        boolean checkedIn = reservation.status() == Reservation.ReservationStatus.CHECKED_IN;

        if (!checkedIn && reservation.status() != Reservation.ReservationStatus.CONFIRMED) {
            throw new InvalidReservationException("Only a booked or checked-in guest can be given a room. This reservation is "
                    + reservation.status().name().toLowerCase(Locale.US).replace('_', ' ') + ".");
        }

        Room room = roomRepository.findById(roomId).orElseThrow(RoomNotFoundException::new);

        if (Objects.equals(reservation.roomId(), room.id())) {
            throw new InvalidReservationException("The guest is already in room " + room.roomNumber() + ".");
        }

        if (room.status() == Room.RoomStatus.MAINTENANCE) {
            throw new NoRoomAvailableException("Room " + room.roomNumber() + " is marked for maintenance.");
        }

        LocalDate from = checkedIn ? LocalDate.now(clock) : reservation.checkInDate();
        LocalDate to = reservation.checkOutDate().isAfter(from) ? reservation.checkOutDate() : from.plusDays(1);

        boolean free = roomRepository.findAvailableOfType(room.roomTypeId(), to, from, reservationId)
                                     .stream()
                                     .anyMatch(candidate -> candidate.id() == room.id());

        if (!free) {
            throw new NoRoomAvailableException("Room " + room.roomNumber() + " isn't free from " + SHORT_DATE.format(from)
                    + " to " + SHORT_DATE.format(to) + ".");
        }

        if (checkedIn) {
            lockPasscodeService.revokePasscodes(reservationId);
        }

        reservationRepository.moveRoom(reservationId, room.id(), room.roomTypeId());

        Reservation assigned = reservationRepository.findById(reservationId).orElseThrow(ReservationNotFoundException::new);

        AuditEvent event = AuditEvent.reservation(reservation.roomId() == null ? AuditAction.ROOM_ASSIGNED : AuditAction.MOVED_ROOM, assigned)
                                     .withDetail("toRoomId", room.id());
        auditService.record(reservation.roomId() == null ? event : event.withDetail("fromRoomId", reservation.roomId()));

        if (checkedIn) {
            issueDoorCode(assigned, room);
        }

        return assigned;
    }

    private void issueDoorCode(Reservation reservation, Room room) {
        LockPasscodeService.PasscodeResult result = lockPasscodeService.issuePasscode(reservation, room);

        if (result.outcome() != LockPasscodeService.PasscodeResult.Outcome.ISSUED || reservation.guestId() == null) {
            return;
        }

        guestRepository.findById(reservation.guestId()).ifPresent(guest -> {
            if (guest.smsConsent()) {
                smsService.sendCheckInComplete(guest, room.roomNumber(), result.passcode());
            }

            emailService.sendCheckInComplete(guest, room.roomNumber(), result.passcode());
        });
    }
}
