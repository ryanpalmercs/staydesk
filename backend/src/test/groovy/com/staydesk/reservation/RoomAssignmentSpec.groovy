package com.staydesk.reservation

import com.staydesk.audit.AuditAction
import com.staydesk.audit.AuditService
import com.staydesk.exception.InvalidReservationException
import com.staydesk.exception.NoRoomAvailableException
import com.staydesk.exception.ReservationNotFoundException
import com.staydesk.exception.RoomNotFoundException
import com.staydesk.model.EncryptedString
import com.staydesk.model.Guest
import com.staydesk.model.Rate
import com.staydesk.model.Reservation
import com.staydesk.model.Room
import com.staydesk.repository.GuestRepository
import com.staydesk.repository.ReservationRepository
import com.staydesk.repository.RoomRepository
import com.staydesk.service.EmailService
import com.staydesk.service.LockPasscodeService
import com.staydesk.service.SmsService
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class RoomAssignmentSpec extends Specification {

    AuditService auditService = Mock()

    static final ZoneId MOTEL = ZoneId.of("America/Chicago")
    static final LocalDate JUL_10 = LocalDate.of(2026, 7, 10)
    static final LocalDate JUL_13 = LocalDate.of(2026, 7, 13)

    ReservationRepository reservationRepository = Mock()
    RoomRepository roomRepository = Mock()
    LockPasscodeService lockPasscodeService = Mock()
    GuestRepository guestRepository = Mock()
    SmsService smsService = Mock()
    EmailService emailService = Mock()

    // "Today" is 7/11, the middle of the 7/10 - 7/13 stay.
    Clock clock = Clock.fixed(LocalDate.of(2026, 7, 11).atTime(12, 0).atZone(MOTEL).toInstant(), MOTEL)

    RoomAssignment roomAssignment = new RoomAssignment(reservationRepository, roomRepository, lockPasscodeService, guestRepository,
            smsService, emailService, clock, auditService)

    private static Reservation reservation(Reservation.ReservationStatus status, Integer roomId = 3,
                                           LocalDate checkIn = JUL_10, LocalDate checkOut = JUL_13) {
        new Reservation(1, 9, 7, roomId, 2, checkIn, checkOut, status, null, null, Rate.RateType.NIGHTLY, 1,
                Reservation.Channel.WALK_IN, false, LocalDateTime.now(), LocalDateTime.now(), "123456", null)
    }

    private static Room room(int id = 5, int number = 12, int roomTypeId = 2, Room.RoomStatus status = Room.RoomStatus.AVAILABLE) {
        new Room(id, number, roomTypeId, status, null, null, LocalDateTime.now(), LocalDateTime.now())
    }

    private static Guest guest(boolean smsConsent) {
        new Guest(7, new EncryptedString("Pat"), new EncryptedString("Lee"), new EncryptedString("pat@example.com"), "hash",
                new EncryptedString("5551234567"), "hash", smsConsent, false, null, null, null, false, false, null,
                Rate.RateType.NIGHTLY, false, Guest.GuestType.INDIVIDUAL, "", LocalDateTime.now(), LocalDateTime.now())
    }

    private static LockPasscodeService.PasscodeResult noLock() {
        new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)
    }

    def "assigns a free room to a booked guest over their whole stay, with no door code"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, null)
        def target = room()
        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(res)]
        roomRepository.findById(5) >> Optional.of(target)

        when:
        roomAssignment.assign(1, 5)

        then:
        1 * roomRepository.findAvailableOfType(2, JUL_13, JUL_10, 1) >> [target]
        1 * reservationRepository.moveRoom(1, 5, 2)
        0 * lockPasscodeService._
    }

    def "a booked guest can be given a room of a different type, and takes on that type"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, null)
        def otherType = room(6, 14, 4)
        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(res)]
        roomRepository.findById(6) >> Optional.of(otherType)
        roomRepository.findAvailableOfType(4, JUL_13, JUL_10, 1) >> [otherType]

        when:
        roomAssignment.assign(1, 6)

        then:
        1 * reservationRepository.moveRoom(1, 6, 4)
    }

    def "moves a checked-in guest from today to checkout, swapping the door code"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN)
        def target = room()
        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(res)]
        roomRepository.findById(5) >> Optional.of(target)

        when:
        roomAssignment.assign(1, 5)

        then:
        1 * roomRepository.findAvailableOfType(2, JUL_13, LocalDate.of(2026, 7, 11), 1) >> [target]
        1 * lockPasscodeService.revokePasscodes(1)
        1 * reservationRepository.moveRoom(1, 5, 2)
        1 * lockPasscodeService.issuePasscode(res, target) >> noLock()
    }

    def "a moved guest gets their new door code by text and email when one is issued"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN)
        def target = room()
        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(res)]
        roomRepository.findById(5) >> Optional.of(target)
        roomRepository.findAvailableOfType(*_) >> [target]
        guestRepository.findById(7) >> Optional.of(guest(true))
        lockPasscodeService.issuePasscode(res, target) >>
                new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.ISSUED, "482913")

        when:
        roomAssignment.assign(1, 5)

        then:
        1 * smsService.sendCheckInComplete(_, 12, "482913")
        1 * emailService.sendCheckInComplete(_, 12, "482913")
    }

    def "a guest past their checkout date is checked against tonight, not a range that ends before it starts"() {
        given: "still checked in on 7/11 with a 7/09 checkout"
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, 3, LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 9))
        def target = room()
        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(res)]
        roomRepository.findById(5) >> Optional.of(target)
        lockPasscodeService.issuePasscode(*_) >> noLock()

        when:
        roomAssignment.assign(1, 5)

        then:
        1 * roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 12), LocalDate.of(2026, 7, 11), 1) >> [target]
        1 * reservationRepository.moveRoom(1, 5, 2)
    }

    def "a room that isn't free is refused with the room number and dates"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, null)
        reservationRepository.findById(1) >> Optional.of(res)
        roomRepository.findById(5) >> Optional.of(room())
        roomRepository.findAvailableOfType(*_) >> []

        when:
        roomAssignment.assign(1, 5)

        then:
        def e = thrown(NoRoomAvailableException)
        e.message == "Room 12 isn't free from Jul 10 to Jul 13."
        0 * reservationRepository.moveRoom(*_)
    }

    def "a room under maintenance is refused, saying so"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CONFIRMED, null))
        roomRepository.findById(5) >> Optional.of(room(5, 12, 2, Room.RoomStatus.MAINTENANCE))

        when:
        roomAssignment.assign(1, 5)

        then:
        def e = thrown(NoRoomAvailableException)
        e.message == "Room 12 is marked for maintenance."
        0 * roomRepository.findAvailableOfType(*_)
        0 * reservationRepository.moveRoom(*_)
    }

    def "moving a guest to the room they're already in is refused, saying so"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CHECKED_IN, 5))
        roomRepository.findById(5) >> Optional.of(room())

        when:
        roomAssignment.assign(1, 5)

        then:
        def e = thrown(InvalidReservationException)
        e.message == "The guest is already in room 12."
        0 * lockPasscodeService._
    }

    @Unroll
    def "a #status reservation can't be given a room"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(status))

        when:
        roomAssignment.assign(1, 5)

        then:
        def e = thrown(InvalidReservationException)
        e.message == "Only a booked or checked-in guest can be given a room. This reservation is " + described + "."
        0 * reservationRepository.moveRoom(*_)

        where:
        status                                  | described
        Reservation.ReservationStatus.CHECKED_OUT | "checked out"
        Reservation.ReservationStatus.CANCELLED   | "cancelled"
        Reservation.ReservationStatus.NO_SHOW     | "no show"
    }

    def "an unknown reservation is reported as not found"() {
        given:
        reservationRepository.findById(1) >> Optional.empty()

        when:
        roomAssignment.assign(1, 5)

        then:
        thrown(ReservationNotFoundException)
    }

    def "an unknown room is reported as not found"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CONFIRMED, null))
        roomRepository.findById(99) >> Optional.empty()

        when:
        roomAssignment.assign(1, 99)

        then:
        thrown(RoomNotFoundException)
    }

    // ---------- audit trail (#507) ----------

    def "moving a checked-in guest is recorded with the room they left and the room they went to"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN)
        def target = room()
        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(res)]
        roomRepository.findById(5) >> Optional.of(target)
        roomRepository.findAvailableOfType(*_) >> [target]
        lockPasscodeService.issuePasscode(*_) >> noLock()

        when:
        roomAssignment.assign(1, 5)

        then:
        1 * auditService.record({ it.action() == AuditAction.MOVED_ROOM && it.details() == [toRoomId: 5, fromRoomId: res.roomId()] })
    }

    def "giving a booked guest their first room is recorded as an assignment"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, null)
        def target = room()
        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(res)]
        roomRepository.findById(5) >> Optional.of(target)
        roomRepository.findAvailableOfType(*_) >> [target]

        when:
        roomAssignment.assign(1, 5)

        then:
        1 * auditService.record({ it.action() == AuditAction.ROOM_ASSIGNED && it.details() == [toRoomId: 5] })
    }
}
