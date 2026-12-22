package com.staydesk.service

import com.staydesk.exception.CardPresentRecordOnlyDisabledException
import com.staydesk.exception.DateConflictException
import com.staydesk.exception.InvalidReservationException
import com.staydesk.exception.NoReusableCredentialException
import com.staydesk.exception.NoRoomAvailableException
import com.staydesk.exception.PosDeviceNotFoundException
import com.staydesk.exception.ReservationNotFoundException
import com.staydesk.exception.RoomNotFoundException
import com.staydesk.exception.RoomTypeUnavailableException
import com.staydesk.exception.RoomUnavailableException
import com.staydesk.model.EncryptedString
import com.staydesk.model.Folio
import com.staydesk.model.Guest
import com.staydesk.model.PosDevice
import com.staydesk.model.Rate
import com.staydesk.model.RateOverride
import com.staydesk.model.Reservation
import com.staydesk.model.ReusablePaymentCredential
import com.staydesk.model.Room
import com.staydesk.model.RoomType
import com.staydesk.model.request.BacklogCheckInRequest
import com.staydesk.model.request.CreateMultiRoomReservationRequest
import com.staydesk.provider.ProviderFactory
import com.staydesk.repository.*
import com.staydesk.security.PiiCipher
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Unroll

import java.time.LocalDate
import java.time.LocalDateTime

class ReservationServiceSpec extends Specification {

    ReservationRepository reservationRepository = Mock()
    RoomRepository roomRepository = Mock()
    RoomTypeRepository roomTypeRepository = Mock()
    RoomTypeAvailabilityRepository roomTypeAvailabilityRepository = Mock()
    FolioRepository folioRepository = Mock()
    RateRepository rateRepository = Mock()
    RateOverrideRepository rateOverrideRepository = Mock()
    PaymentService paymentService = Mock()
    FolioService folioService = Mock()
    GuestRepository guestRepository = Mock()
    SmsService smsService = Mock()
    EmailService emailService = Mock()
    LockPasscodeService lockPasscodeService = Mock()
    ProviderFactory providerFactory = Mock()
    PosDeviceRepository posDeviceRepository = Mock()
    PaymentCredentialService paymentCredentialService = Mock()
    PiiCipher piiCipher = Mock()
    ReusablePaymentCredentialRepository reusablePaymentCredentialRepository = Mock()
    HousekeepingService housekeepingService = Mock()

    @Subject
    ReservationService reservationService = new ReservationService(reservationRepository, roomRepository, roomTypeRepository,
            roomTypeAvailabilityRepository, folioRepository, rateRepository, rateOverrideRepository, paymentService, folioService,
            guestRepository, smsService, emailService, lockPasscodeService, providerFactory, posDeviceRepository, paymentCredentialService,
            piiCipher, reusablePaymentCredentialRepository, housekeepingService)

    private static Reservation reservation(Reservation.ReservationStatus status, Reservation.Channel channel,
                                           Rate.RateType rateType = Rate.RateType.NIGHTLY) {
        new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                status, null, null, rateType, 1, channel, false, LocalDateTime.now(), LocalDateTime.now(), "123456", null)
    }

    def "marks a CONFIRMED PHONE reservation as NO_SHOW, refunds all but first night, and closes the folio"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        folioRepository.findById(9) >> Optional.of(folio)
        paymentService.isRoomPaymentSettled(9) >> true
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.markNoShow(1)

        then:
        1 * paymentService.refundReservationShare(folio, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(240)) == 0 },
                { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 })
        1 * folioRepository.closeFolio(9)
        result.status() == Reservation.ReservationStatus.NO_SHOW
        result.roomId() == res.roomId()
    }

    @Unroll
    def "marks a CONFIRMED #channel reservation with a captured ROOM payment as NO_SHOW and refunds all but first night"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, channel)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        folioRepository.findById(9) >> Optional.of(folio)
        paymentService.isRoomPaymentSettled(9) >> true
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.markNoShow(1)

        then:
        1 * paymentService.refundReservationShare(folio, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(240)) == 0 },
                { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 })
        0 * paymentService.cancelOpenHolds(_)
        1 * folioRepository.closeFolio(9)
        result.status() == Reservation.ReservationStatus.NO_SHOW

        where:
        channel << [Reservation.Channel.WALK_IN, Reservation.Channel.PHONE]
    }

    @Unroll
    def "marks a CONFIRMED #channel reservation with no captured payment as NO_SHOW, cancels open holds, and attempts no refund"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, channel)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.findById(9) >> Optional.of(folio)
        paymentService.isRoomPaymentSettled(9) >> false
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.markNoShow(1)

        then:
        0 * paymentService.refundReservationShare(_, _, _)
        1 * paymentService.cancelOpenHolds(folio)
        1 * folioRepository.closeFolio(9)
        result.status() == Reservation.ReservationStatus.NO_SHOW

        where:
        channel << [Reservation.Channel.WALK_IN, Reservation.Channel.PHONE]
    }

    def "does not cancel open holds for a no-payment no-show when a sibling reservation on the same folio is still active"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.findById(9) >> Optional.of(folio)
        paymentService.isRoomPaymentSettled(9) >> false
        reservationRepository.existsOtherActiveByFolioId(9, 1) >> true
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.markNoShow(1)

        then:
        0 * paymentService.refundReservationShare(_, _, _)
        0 * paymentService.cancelOpenHolds(_)
        0 * folioRepository.closeFolio(_)
        result.status() == Reservation.ReservationStatus.NO_SHOW
    }

    @Unroll
    def "throws InvalidReservationException when status is #status"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(status, Reservation.Channel.PHONE))

        when:
        reservationService.markNoShow(1)

        then:
        thrown(InvalidReservationException)

        where:
        status << [Reservation.ReservationStatus.CHECKED_IN, Reservation.ReservationStatus.CHECKED_OUT,
                   Reservation.ReservationStatus.CANCELLED, Reservation.ReservationStatus.NO_SHOW]
    }

    def "transitions status without throwing when the reservation has no folio"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        folioRepository.findById(9) >> Optional.empty()
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.markNoShow(1)

        then:
        0 * paymentService.refundReservationShare(_, _, _)
        0 * folioRepository.closeFolio(_)
        result.status() == Reservation.ReservationStatus.NO_SHOW
    }

    @Unroll
    def "computes the pre-tax first-night base amount correctly for #rateType"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, rateType)
        def rate = new Rate(1, rateType.name(), 1, rateAmount, LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(500), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(rateType, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        paymentService.isRoomPaymentSettled(9) >> true
        reservationRepository.save(_) >> { Reservation r -> r }
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }   // identity: isolates division math from tax logic

        when:
        reservationService.markNoShow(1)

        then:
        1 * paymentService.refundReservationShare(folio, _, { BigDecimal amt -> amt.compareTo(expectedBase) == 0 })

        where:
        rateType               | rateAmount              || expectedBase
        Rate.RateType.NIGHTLY  | BigDecimal.valueOf(80)  || BigDecimal.valueOf(80)
        Rate.RateType.WEEKLY_5 | BigDecimal.valueOf(350) || BigDecimal.valueOf(70.00)
        Rate.RateType.WEEKLY_7 | BigDecimal.valueOf(490) || BigDecimal.valueOf(70.00)
    }

    def "cancelReservation refunds only this reservation's share and leaves the folio open when a sibling reservation on the same folio is still active"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioRepository.findById(9) >> Optional.of(folio)
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        reservationRepository.save(_) >> { Reservation r -> r }
        // a sibling multi-room reservation on the same folio is still CONFIRMED
        reservationRepository.existsOtherActiveByFolioId(9, 1) >> true
        guestRepository.findById(_) >> Optional.empty()
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()

        when:
        def result = reservationService.cancelReservation(1)

        then:
        // 3 nights at 80/night, this reservation's own share only
        1 * paymentService.refundReservationShare(folio, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(240)) == 0 }, BigDecimal.ZERO)
        0 * paymentService.cancelOpenHolds(_)
        0 * folioRepository.closeFolio(_)
        result.status() == Reservation.ReservationStatus.CANCELLED
    }

    def "checkOut schedules a 30-day credential expiry after closing the folio"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.PHONE)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        folioService.postCharge(_, _, _) >> folio
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture(_) >> true

        when:
        reservationService.checkOut(1)

        then:
        1 * paymentCredentialService.scheduleExpiry(9, { LocalDateTime expiry ->
            expiry.isAfter(LocalDateTime.now().plusDays(29)) && expiry.isBefore(LocalDateTime.now().plusDays(31))
        })
    }

    def "checkOut marks the room dirty for housekeeping"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.PHONE)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        folioService.postCharge(_, _, _) >> folio
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture(_) >> true

        when:
        reservationService.checkOut(1)

        then:
        1 * housekeepingService.markDirty(3)
    }

    def "checkOut posts no additional room nights when they were already posted at check-in"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture(_) >> true

        when:
        reservationService.checkOut(1)

        then:
        0 * folioService.postCharge(*_)
    }

    def "checkOut auto-captures and marks the folio paid when manual capture isn't required"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture({ it.id() == 9 }) >> false

        when:
        reservationService.checkOut(1)

        then:
        1 * paymentService.capture({ it.id() == 9 })
        1 * folioRepository.save({ Folio f -> f.paidAt() != null })
    }

    def "checkOut leaves the folio unpaid, for manual capture, when requiresManualCapture is true"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture({ it.id() == 9 }) >> true

        when:
        reservationService.checkOut(1)

        then:
        0 * paymentService.capture(*_)
    }

    def "checkOut auto-captures for a PHONE reservation whose room charge already covers the total"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        // PHONE bookings post every room period upfront at creation (#292/#266), so nothing is left to post at checkout
        folioService.countRoomChargesPosted(9) >> 3
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture({ it.id() == 9 }) >> false

        when:
        reservationService.checkOut(1)

        then:
        0 * folioService.postCharge(*_)
        1 * paymentService.capture({ it.id() == 9 })
        1 * folioRepository.save({ Folio f -> f.paidAt() != null })
    }

    def "checkOut still requires manual capture for a PHONE reservation with real money owed beyond the room charge"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(265), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture({ it.id() == 9 }) >> true

        when:
        reservationService.checkOut(1)

        then:
        0 * paymentService.capture(*_)
    }

    def "checkOut leaves the folio open and skips capture and credential expiry when a sibling reservation on the same folio is still active"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3
        folioRepository.save(_) >> { Folio f -> f }
        // a sibling multi-room reservation on the same folio is still CONFIRMED/CHECKED_IN
        reservationRepository.existsOtherActiveByFolioId(9, 1) >> true

        when:
        reservationService.checkOut(1)

        then:
        0 * paymentService.requiresManualCapture(_)
        0 * paymentService.capture(_)
        0 * folioRepository.save({ Folio f -> f.status() == Folio.FolioStatus.CLOSED })
        0 * paymentCredentialService.scheduleExpiry(_, _)
    }

    private static BacklogCheckInRequest backlogRequest(String email = null, String phoneNumber = null) {
        new BacklogCheckInRequest(5, "James", "Reece", email, phoneNumber,
                LocalDate.of(2026, 8, 21), LocalDate.of(2026, 8, 28), null, null)
    }

    def "backlogCheckIn creates a placeholder guest, then a CHECKED_IN reservation and its folio, with no payment activity"() {
        given:
        def room = new Room(5, 26, 2, Room.RoomStatus.AVAILABLE, null, null, LocalDateTime.now(), LocalDateTime.now())
        def savedGuest = new Guest(9, new EncryptedString("James"), new EncryptedString("Reece"),
                new EncryptedString("backlog@placeholder"), "hashed-placeholder-email", new EncryptedString("0000000000"),
                "hashed-placeholder-phone", false, false, null, null, null, false, false, null, Rate.RateType.NIGHTLY, false,
                Guest.GuestType.INDIVIDUAL, "", LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(20, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def savedReservation = new Reservation(11, 20, 9, 5, 2, LocalDate.of(2026, 8, 21), LocalDate.of(2026, 8, 28),
                Reservation.ReservationStatus.CHECKED_IN, LocalDate.of(2026, 8, 21).atTime(15, 0), null,
                Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false, LocalDateTime.now(), LocalDateTime.now(), "123456", null)

        roomRepository.findById(5) >> Optional.of(room)
        piiCipher.hash(_) >> "hashed-placeholder-email"
        guestRepository.findByEmailHash("hashed-placeholder-email") >> Optional.empty()
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.findOverlapping(5, _, _) >> []

        when:
        def result = reservationService.backlogCheckIn(backlogRequest())

        then:
        1 * guestRepository.save({ Guest g ->
            g.firstName().value() == "James" && g.lastName().value() == "Reece" &&
                    g.phoneNumber().value() == "0000000000" && !g.smsConsent()
        }) >> savedGuest
        1 * folioRepository.save({ Folio f ->
            f.status() == Folio.FolioStatus.OPEN && f.total().compareTo(BigDecimal.ZERO) == 0
        }) >> savedFolio
        1 * reservationRepository.save({ Reservation r ->
            r.folioId() == 20 && r.guestId() == 9 && r.roomId() == 5 && r.roomTypeId() == 2 &&
                    r.status() == Reservation.ReservationStatus.CHECKED_IN && r.checkedInAt() != null &&
                    r.checkedOutAt() == null && r.rateType() == Rate.RateType.NIGHTLY && r.guestCount() == 1 &&
                    r.channel() == Reservation.Channel.WALK_IN
        }) >> savedReservation
        0 * paymentService._
        result.status() == Reservation.ReservationStatus.CHECKED_IN
    }

    def "backlogCheckIn reuses an existing guest found by email hash instead of creating a new one"() {
        given:
        def room = new Room(5, 26, 2, Room.RoomStatus.AVAILABLE, null, null, LocalDateTime.now(), LocalDateTime.now())
        def existingGuest = new Guest(3, new EncryptedString("James"), new EncryptedString("Reece"),
                new EncryptedString("james@example.com"), "hashed-real-email", new EncryptedString("5551234567"),
                "hashed-real-phone", true, false, null, null, null, false, false, null, Rate.RateType.NIGHTLY, false,
                Guest.GuestType.INDIVIDUAL, "", LocalDateTime.now(), LocalDateTime.now())

        roomRepository.findById(5) >> Optional.of(room)
        piiCipher.hash("james@example.com") >> "hashed-real-email"
        guestRepository.findByEmailHash("hashed-real-email") >> Optional.of(existingGuest)
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.findOverlapping(5, _, _) >> []
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> { Folio f -> f }

        when:
        def result = reservationService.backlogCheckIn(backlogRequest("James@Example.com"))

        then:
        0 * guestRepository.save(_)
        result.guestId() == 3
    }

    def "backlogCheckIn throws RoomNotFoundException when the room doesn't exist"() {
        given:
        roomRepository.findById(5) >> Optional.empty()

        when:
        reservationService.backlogCheckIn(backlogRequest())

        then:
        thrown(RoomNotFoundException)
        0 * guestRepository.save(_)
        0 * reservationRepository.save(_)
    }

    def "backlogCheckIn throws RoomUnavailableException when the room is in MAINTENANCE"() {
        given:
        def room = new Room(5, 26, 2, Room.RoomStatus.MAINTENANCE, null, null, LocalDateTime.now(), LocalDateTime.now())
        roomRepository.findById(5) >> Optional.of(room)

        when:
        reservationService.backlogCheckIn(backlogRequest())

        then:
        thrown(RoomUnavailableException)
        0 * guestRepository.save(_)
        0 * reservationRepository.save(_)
    }

    def "backlogCheckIn throws RoomUnavailableException when the room has an overlapping reservation for those dates"() {
        given:
        def room = new Room(5, 26, 2, Room.RoomStatus.AVAILABLE, null, null, LocalDateTime.now(), LocalDateTime.now())
        def conflicting = new Reservation(9, 99, 3, 5, 2, LocalDate.of(2026, 8, 20), LocalDate.of(2026, 8, 25),
                Reservation.ReservationStatus.CHECKED_IN, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN,
                false, LocalDateTime.now(), LocalDateTime.now(), "111222", null)
        roomRepository.findById(5) >> Optional.of(room)
        reservationRepository.findOverlapping(5, LocalDate.of(2026, 8, 28), LocalDate.of(2026, 8, 21)) >> [conflicting]

        when:
        reservationService.backlogCheckIn(backlogRequest())

        then:
        thrown(RoomUnavailableException)
        0 * guestRepository.save(_)
        0 * reservationRepository.save(_)
    }

    def "backlogCheckIn throws InvalidReservationException when checkOutDate is not after checkInDate"() {
        given:
        def request = new BacklogCheckInRequest(5, "James", "Reece", null, null,
                LocalDate.of(2026, 8, 21), LocalDate.of(2026, 8, 21), null, null)

        when:
        reservationService.backlogCheckIn(request)

        then:
        thrown(InvalidReservationException)
        0 * roomRepository.findById(_)
    }

    def "syncBacklogFolios posts the missing GUEST ROOM charges for a CHECKED_IN reservation with an empty folio"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findAll() >> [res]
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 0
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }

        when:
        def result = reservationService.syncBacklogFolios()

        then:
        // reservation() spans 2026-07-10 -> 2026-07-13: 3 nights
        3 * folioService.postCharge(_, "GUEST ROOM", _)
        0 * paymentService._
        result.syncedCount() == 1
        result.confirmationCodes() == ["123456"]
    }

    def "syncBacklogFolios skips a reservation whose folio is already fully posted"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findAll() >> [res]
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioService.countRoomChargesPosted(9) >> 3

        when:
        def result = reservationService.syncBacklogFolios()

        then:
        0 * folioService.postCharge(*_)
        result.syncedCount() == 0
        result.confirmationCodes() == []
    }

    def "syncBacklogFolios ignores reservations that aren't CHECKED_IN"() {
        given:
        reservationRepository.findAll() >> [reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE)]

        when:
        def result = reservationService.syncBacklogFolios()

        then:
        0 * folioRepository.getFolioByReservationId(_)
        0 * folioService.postCharge(*_)
        result.syncedCount() == 0
    }

    private static ReusablePaymentCredential credential(LocalDateTime expiresAt = null) {
        new ReusablePaymentCredential(4, 9, 1, "authorizenet", "cust-1", "tok-1", "4242",
                false, null, expiresAt, LocalDateTime.now(), LocalDateTime.now())
    }

    def "reconcileRoomCharges posts a positive adjustment when an already-posted night was priced at a lower guest count"() {
        // Direct regression test for the original bug: 1 night posted at creation under guestCount=1
        // ($51.81, WEEKLY_7), then the reservation's guestCount was corrected to 2 before check-in
        // ($55.00/night at the correct rate). Reconciling should post the $3.19 shortfall.
        given:
        def res = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 9),
                Reservation.ReservationStatus.CHECKED_IN, null, null, Rate.RateType.WEEKLY_7, 2, Reservation.Channel.WALK_IN, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(51.81), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "WEEKLY_7", 2, BigDecimal.valueOf(385), LocalDateTime.now(), LocalDateTime.now())

        folioRepository.findById(9) >> Optional.of(folio)
        folioService.countRoomChargesPosted(9) >> 1
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 2) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(51.81)

        when:
        reservationService.reconcileRoomCharges(res)

        then:
        1 * folioService.postAdjustment(folio, "ROOM CHARGE RECONCILIATION", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(3.19)) == 0 })
    }

    def "reconcileRoomCharges posts a negative adjustment when the guest's current state now resolves a cheaper rate"() {
        given:
        def res = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                Reservation.ReservationStatus.CHECKED_IN, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(200), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        folioRepository.findById(9) >> Optional.of(folio)
        folioService.countRoomChargesPosted(9) >> 1
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        // guest is now flagged Regular Guest, so it short-circuits past the (now-stale) override
        guestRepository.findById(7) >> Optional.of(regularGuest())
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(200)

        when:
        reservationService.reconcileRoomCharges(res)

        then:
        1 * folioService.postAdjustment(folio, "ROOM CHARGE RECONCILIATION", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(-120)) == 0 })
    }

    def "reconcileRoomCharges does nothing when no nights have been posted yet"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        folioRepository.findById(9) >> Optional.of(folio)
        folioService.countRoomChargesPosted(9) >> 0

        when:
        reservationService.reconcileRoomCharges(res)

        then:
        0 * folioService.sumRoomChargesPosted(_)
        0 * folioService.postAdjustment(*_)
    }

    def "reconcileRoomCharges does nothing for a #status reservation"() {
        given:
        def res = reservation(status, Reservation.Channel.WALK_IN)

        when:
        reservationService.reconcileRoomCharges(res)

        then:
        0 * folioRepository.findById(_)
        0 * folioService.postAdjustment(*_)

        where:
        status << [Reservation.ReservationStatus.CANCELLED, Reservation.ReservationStatus.NO_SHOW, Reservation.ReservationStatus.CHECKED_OUT]
    }

    def "reconcileRoomCharges does nothing when the folio is CLOSED"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN)
        def closedFolio = new Folio(9, Folio.FolioStatus.CLOSED, BigDecimal.valueOf(240), LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())
        folioRepository.findById(9) >> Optional.of(closedFolio)

        when:
        reservationService.reconcileRoomCharges(res)

        then:
        0 * folioService.countRoomChargesPosted(_)
        0 * folioService.postAdjustment(*_)
    }

    def "updateReservation reconciles already-posted room charges against the newly-saved guestCount"() {
        given:
        def existing = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.WEEKLY_7)
        def incoming = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 9),
                Reservation.ReservationStatus.CHECKED_IN, null, null, Rate.RateType.WEEKLY_7, 2, Reservation.Channel.WALK_IN, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(51.81), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "WEEKLY_7", 2, BigDecimal.valueOf(385), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(existing)
        reservationRepository.findOverlapping(3, incoming.checkOutDate(), incoming.checkInDate()) >> []
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.findById(9) >> Optional.of(folio)
        folioService.countRoomChargesPosted(9) >> 1
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 2) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(51.81)

        when:
        reservationService.updateReservation(1, incoming)

        then:
        1 * folioService.postAdjustment(folio, "ROOM CHARGE RECONCILIATION", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(3.19)) == 0 })
    }

    def "extendStay charges the stored credential per added night, priced at the same tier, and updates checkOutDate"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.WEEKLY_7)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "WEEKLY_7", 1, BigDecimal.valueOf(350), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 17), LocalDate.of(2026, 7, 13)) >> []
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [credential()]
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(50)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.distinctPerNightExtras(9) >> []
        // the 3 original nights were already posted at exactly what WEEKLY_7 tiers them to - no drift
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(150)
        folioService.postAdjustment(_, _, _) >> { it[0] }
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 17))

        then:
        // 4 added nights at the WEEKLY_7 tier's per-night rate (350 / 7 = 50)
        1 * paymentService.chargeStoredCredential({ it.id() == 9 }, { it.id() == 4 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(200)) == 0 }, _, _)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 17)
        result.reservation().checkInDate() == LocalDate.of(2026, 7, 10)
        result.reservation().rateType() == Rate.RateType.WEEKLY_7
        result.amountCharged().compareTo(BigDecimal.valueOf(200)) == 0
    }

    def "extendStay also tops up an existing PER_NIGHT extra for just the added nights"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 13)) >> []
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [credential()]
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.distinctPerNightExtras(9) >> [new FolioService.PerNightExtraCharge(2, "Pet Fee", BigDecimal.valueOf(25), 1)]
        folioService.postCharge(_, "PET FEE", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(25)) == 0 }, 2, 1) >>
                { Folio f, String d, BigDecimal amt, Integer extraId, Integer qty -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(240)
        folioService.postAdjustment(_, _, _) >> { it[0] }
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 14))

        then:
        // 1 added night: 80 room + 25 pet fee
        1 * paymentService.chargeStoredCredential({ it.id() == 9 }, _, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(105)) == 0 }, _, _)
        result.amountCharged().compareTo(BigDecimal.valueOf(105)) == 0
    }

    def "estimateExtendStayCharge includes both the added room nights and any PER_NIGHT extras, without charging or posting anything"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.distinctPerNightExtras(9) >> [new FolioService.PerNightExtraCharge(2, "Pet Fee", BigDecimal.valueOf(25), 1)]
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationService.estimateExtendStayCharge(1, LocalDate.of(2026, 7, 14))

        then:
        // 1 added night: 80 room + 25 pet fee
        0 * folioService.postCharge(*_)
        0 * paymentService.chargeStoredCredential(*_)
        0 * reservationRepository.save(_)
        result.total().compareTo(BigDecimal.valueOf(105)) == 0
    }

    def "estimateExtendStayCharge throws InvalidReservationException when the reservation isn't CHECKED_IN"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN)
        reservationRepository.findById(1) >> Optional.of(res)

        when:
        reservationService.estimateExtendStayCharge(1, LocalDate.of(2026, 7, 20))

        then:
        thrown(InvalidReservationException)
    }

    def "extendStay throws InvalidReservationException when the reservation isn't CHECKED_IN"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN)
        reservationRepository.findById(1) >> Optional.of(res)

        when:
        reservationService.extendStay(1, LocalDate.of(2026, 7, 20))

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.save(_)
        0 * paymentService.chargeStoredCredential(*_)
    }

    def "extendStay throws InvalidReservationException when the new checkout isn't after the current one"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN)
        reservationRepository.findById(1) >> Optional.of(res)

        when:
        reservationService.extendStay(1, LocalDate.of(2026, 7, 13))

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.save(_)
        0 * paymentService.chargeStoredCredential(*_)
    }

    def "extendStay reconciles the original nights into the new tier, not just the newly added nights, when the extension crosses into a longer-stay tier"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def weekly5Rate = new Rate(2, "WEEKLY_5", 1, BigDecimal.valueOf(325), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 16), LocalDate.of(2026, 7, 13)) >> []
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        // original 3 nights were already posted at NIGHTLY (80/night = 240 total); the 3 added nights
        // (total stay = 6) bring the whole stay into the WEEKLY_5 tier (325/5 = 65/night), and the
        // reconciliation should retroactively re-price the original 3 nights into that tier too
        // (325 * 3/5 = 195), crediting the 45 difference rather than leaving them stale at NIGHTLY.
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_5, 1) >> Optional.of(weekly5Rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [credential()]
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(65)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.distinctPerNightExtras(9) >> []
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(240)
        folioService.postAdjustment(_, "GUEST ROOM TIER RECONCILIATION", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(-45)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 16))

        then:
        // 3 added nights at 65/night (195) plus the -45 retroactive credit on the original nights = 150
        1 * paymentService.chargeStoredCredential({ it.id() == 9 }, _, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(150)) == 0 }, _, _)
        result.reservation().rateType() == Rate.RateType.WEEKLY_5
        result.amountCharged().compareTo(BigDecimal.valueOf(150)) == 0
    }

    def "extendStay charges per added night when the extension stays within the reservation's current tier"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 13)) >> []
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [credential()]
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.distinctPerNightExtras(9) >> []
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(240)
        folioService.postAdjustment(_, _, _) >> { it[0] }
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 14))

        then:
        1 * paymentService.chargeStoredCredential({ it.id() == 9 }, _, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }, _, _)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 14)
        result.reservation().rateType() == Rate.RateType.NIGHTLY
        result.amountCharged().compareTo(BigDecimal.valueOf(80)) == 0
    }

    def "extendStay throws DateConflictException when another reservation occupies the room during the extension window"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def conflicting = new Reservation(2, 99, 8, 4, 2, LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 15),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN,
                false, LocalDateTime.now(), LocalDateTime.now(), "654321", null)
        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 16), LocalDate.of(2026, 7, 13)) >> [conflicting]

        when:
        reservationService.extendStay(1, LocalDate.of(2026, 7, 16))

        then:
        thrown(DateConflictException)
        0 * reservationRepository.save(_)
        0 * paymentService.chargeStoredCredential(*_)
    }

    def "extendStay throws RoomTypeUnavailableException when a not-yet-checked-in reservation for the same room type would be double-booked"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)

        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 13)) >> []
        guestRepository.findById(7) >> Optional.empty()
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 1, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 14), 1) >> false

        when:
        reservationService.extendStay(1, LocalDate.of(2026, 7, 14))

        then:
        thrown(RoomTypeUnavailableException)
        0 * reservationRepository.save(_)
        0 * paymentService.chargeStoredCredential(*_)
    }

    def "extendStay lets a Regular Guest extend past room-type capacity, taking priority over a not-yet-checked-in reservation"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 13)) >> []
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.of(regularGuest())
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [credential()]
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.distinctPerNightExtras(9) >> []
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(240)
        folioService.postAdjustment(_, _, _) >> { it[0] }
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 14))

        then:
        // room-type capacity is never even checked for a Regular Guest
        0 * roomTypeRepository.findById(_)
        0 * roomTypeAvailabilityRepository.isAvailableForRange(*_)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 14)
        result.amountCharged().compareTo(BigDecimal.valueOf(80)) == 0
    }

    def "extendStay throws NoReusableCredentialException when there's no active credential on file"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 13)) >> []
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> []
        folioService.postCharge(_, "GUEST ROOM", _) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.distinctPerNightExtras(9) >> []
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(240)
        folioService.postAdjustment(_, _, _) >> { it[0] }

        when:
        reservationService.extendStay(1, LocalDate.of(2026, 7, 14))

        then:
        thrown(NoReusableCredentialException)
        0 * reservationRepository.save(_)
        0 * paymentService.chargeStoredCredential(*_)
    }

    def "extendStay throws NoReusableCredentialException when the only credential on file is the record-only stand-in"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def recordOnlyCredential = new ReusablePaymentCredential(4, 9, 1, "elavon_cpi_manual", "cust-1", "tok-1", "4242",
                false, null, null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 13)) >> []
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [recordOnlyCredential]
        folioService.postCharge(_, "GUEST ROOM", _) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.distinctPerNightExtras(9) >> []
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(240)
        folioService.postAdjustment(_, _, _) >> { it[0] }

        when:
        reservationService.extendStay(1, LocalDate.of(2026, 7, 14))

        then:
        thrown(NoReusableCredentialException)
        0 * reservationRepository.save(_)
        0 * paymentService.chargeStoredCredential(*_)
    }

    def "extendStayTerminal charges the paired POS device for the added periods and updates checkOutDate"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())

        posDeviceRepository.findById(6) >> Optional.of(device)
        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 13)) >> []
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        providerFactory.getCardPresentProviderName() >> "elavon_cpi"
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.distinctPerNightExtras(9) >> []
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(240)
        folioService.postAdjustment(_, _, _) >> { it[0] }
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.extendStayTerminal(1, LocalDate.of(2026, 7, 14), 6)

        then:
        1 * paymentService.chargeCardPresent({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }, "elavon_cpi", "dev-token-1", _, _)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 14)
        result.amountCharged().compareTo(BigDecimal.valueOf(80)) == 0
    }

    def "extendStayTerminal throws PosDeviceNotFoundException when the given device doesn't resolve"() {
        given:
        posDeviceRepository.findById(6) >> Optional.empty()

        when:
        reservationService.extendStayTerminal(1, LocalDate.of(2026, 7, 16), 6)

        then:
        thrown(PosDeviceNotFoundException)
        0 * reservationRepository.findById(_)
        0 * paymentService.chargeCardPresent(*_)
    }

    def "extendStayTerminal falls back to record-only charging when no device is given and record-only is enabled"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        providerFactory.isCardPresentRecordOnly() >> true
        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 13)) >> []
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        providerFactory.getCardPresentProviderName() >> "elavon_cpi_manual"
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.distinctPerNightExtras(9) >> []
        folioService.sumRoomChargesPosted(9) >> BigDecimal.valueOf(240)
        folioService.postAdjustment(_, _, _) >> { it[0] }
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.extendStayTerminal(1, LocalDate.of(2026, 7, 14), null)

        then:
        1 * paymentService.chargeCardPresent({ it.id() == 9 }, _, "elavon_cpi_manual", "no-device-record-only", _, _)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 14)
        0 * posDeviceRepository.findById(_)
    }

    def "extendStayTerminal throws CardPresentRecordOnlyDisabledException when no device is given and record-only is disabled"() {
        given:
        providerFactory.isCardPresentRecordOnly() >> false

        when:
        reservationService.extendStayTerminal(1, LocalDate.of(2026, 7, 16), null)

        then:
        thrown(CardPresentRecordOnlyDisabledException)
        0 * reservationRepository.findById(_)
        0 * paymentService.chargeCardPresent(*_)
    }

    private static Room availableRoom() {
        new Room(5, 101, 2, Room.RoomStatus.AVAILABLE, null, null, LocalDateTime.now(), LocalDateTime.now())
    }

    def "checkIn charges the folio's real total, including any already-posted extras, for a WALK_IN reservation"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def room = availableRoom()
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(155), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 10), 1) >> [room]
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 1
        folioService.sumRoomChargesPosted(9) >> BigDecimal.ZERO
        folioService.postAdjustment(_, _, _) >> { args -> args[0] }
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(315), null, LocalDateTime.now(), LocalDateTime.now()))
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        when:
        reservationService.checkIn(1, 5, "cred-1", "token-1")

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(315)) == 0 }, _, "token-1", _)
    }

    def "checkIn does not re-charge the full stay when the folio was already charged in full before check-in"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def room = availableRoom()
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 10), 1) >> [room]
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        folioRepository.findById(9) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3
        folioService.sumRoomChargesPosted(9) >> BigDecimal.ZERO
        folioService.postAdjustment(_, _, _) >> { args -> args[0] }
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        when:
        reservationService.checkIn(1, 5, "cred-1", "token-1")

        then:
        0 * folioService.postCharge(_, _, _)
        0 * paymentService.chargeFullStay(_, _, _, _, _, _)
    }

    def "checkInTerminal charges the folio's real total, including any already-posted extras, for a WALK_IN reservation"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def room = availableRoom()
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(155), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())

        posDeviceRepository.findById(6) >> Optional.of(device)
        reservationRepository.findById(1) >> Optional.of(res)
        roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 10), 1) >> [room]
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 1
        folioService.sumRoomChargesPosted(9) >> BigDecimal.ZERO
        folioService.postAdjustment(_, _, _) >> { args -> args[0] }
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(315), null, LocalDateTime.now(), LocalDateTime.now()))
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        when:
        reservationService.checkInTerminal(1, 5, 6)

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(315)) == 0 }, _, "dev-token-1", _)
    }

    def "checkInTerminal does not re-charge the full stay when the folio was already charged in full before check-in"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def room = availableRoom()
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())

        posDeviceRepository.findById(6) >> Optional.of(device)
        reservationRepository.findById(1) >> Optional.of(res)
        roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 10), 1) >> [room]
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        folioRepository.findById(9) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3
        folioService.sumRoomChargesPosted(9) >> BigDecimal.ZERO
        folioService.postAdjustment(_, _, _) >> { args -> args[0] }
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        when:
        reservationService.checkInTerminal(1, 5, 6)

        then:
        0 * folioService.postCharge(_, _, _)
        0 * paymentService.chargeFullStay(_, _, _, _, _, _)
    }

    def "checkIn charges the remaining room total for a PHONE reservation that deferred payment to check-in"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def room = availableRoom()
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 10), 1) >> [room]
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 1
        folioService.sumRoomChargesPosted(9) >> BigDecimal.ZERO
        folioService.postAdjustment(_, _, _) >> { args -> args[0] }
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(160), null, LocalDateTime.now(), LocalDateTime.now()))
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        when:
        reservationService.checkIn(1, 5, "cred-1", "token-1")

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(160)) == 0 }, _, "token-1", _)
    }

    def "checkInTerminal does not charge a PHONE reservation that already paid in full at booking"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def room = availableRoom()
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())

        posDeviceRepository.findById(6) >> Optional.of(device)
        reservationRepository.findById(1) >> Optional.of(res)
        roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 10), 1) >> [room]
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        folioRepository.findById(9) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3
        folioService.sumRoomChargesPosted(9) >> BigDecimal.ZERO
        folioService.postAdjustment(_, _, _) >> { args -> args[0] }
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        when:
        reservationService.checkInTerminal(1, 5, 6)

        then:
        0 * folioService.postCharge(_, _, _)
        0 * paymentService.chargeFullStay(_, _, _, _, _, _)
    }

    def "payFullStayNow charges the folio's real total, including any already-posted extras, for a WALK_IN reservation, without assigning a room or creating a hold"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(155), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 1
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }

        when:
        reservationService.payFullStayNow(1, "token-1")

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(315)) == 0 }, _, "token-1", _)
        0 * reservationRepository.assignRoom(_, _)
        0 * lockPasscodeService.issuePasscode(_, _)
        0 * paymentService.createIncidentalHold(_, _, _, _)
    }

    def "payFullStayNow throws InvalidReservationException when the folio was already charged in full"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3

        when:
        reservationService.payFullStayNow(1, "token-1")

        then:
        thrown(InvalidReservationException)
        0 * folioService.postCharge(_, _, _)
        0 * paymentService.chargeFullStay(_, _, _, _, _, _)
    }

    def "payFullStayNow throws InvalidReservationException for a non-WALK_IN reservation"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        reservationRepository.findById(1) >> Optional.of(res)

        when:
        reservationService.payFullStayNow(1, "token-1")

        then:
        thrown(InvalidReservationException)
        0 * paymentService.chargeFullStay(_, _, _, _, _, _)
    }

    def "payFullStayNowTerminal charges the folio's real total, including any already-posted extras, for a WALK_IN reservation, without assigning a room or creating a hold"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(155), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())

        posDeviceRepository.findById(6) >> Optional.of(device)
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 1
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }

        when:
        reservationService.payFullStayNowTerminal(1, 6)

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(315)) == 0 }, _, "dev-token-1", _)
        0 * reservationRepository.assignRoom(_, _)
        0 * lockPasscodeService.issuePasscode(_, _)
        0 * paymentService.createIncidentalHold(_, _, _, _)
    }

    def "payFullStayNowTerminal throws InvalidReservationException when the folio was already charged in full"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())

        posDeviceRepository.findById(6) >> Optional.of(device)
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3

        when:
        reservationService.payFullStayNowTerminal(1, 6)

        then:
        thrown(InvalidReservationException)
        0 * folioService.postCharge(_, _, _)
        0 * paymentService.chargeFullStay(_, _, _, _, _, _)
    }

    def "estimateCheckInCharge combines the folio's current total with the remaining room nights for a WALK_IN reservation"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(155), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 1
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationService.estimateCheckInCharge(1)

        then:
        result.total().compareTo(BigDecimal.valueOf(315)) == 0
        result.roomChargeDue()
    }

    def "estimateCheckInCharge reports no room charge due once the folio is already fully posted"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 3

        when:
        def result = reservationService.estimateCheckInCharge(1)

        then:
        result.total().compareTo(BigDecimal.valueOf(240)) == 0
        !result.roomChargeDue()
    }

    def "estimateCheckInCharge computes the remaining room charge for a PHONE reservation that deferred payment to check-in"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.countRoomChargesPosted(9) >> 1
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationService.estimateCheckInCharge(1)

        then:
        result.total().compareTo(BigDecimal.valueOf(160)) == 0
        result.roomChargeDue()
    }

    private static Guest legacyPricedGuest(BigDecimal legacyAmount = BigDecimal.valueOf(50), Rate.RateType legacyRateType = Rate.RateType.NIGHTLY) {
        new Guest(7, new EncryptedString("James"), new EncryptedString("Reece"), new EncryptedString("james@example.com"),
                "hash", new EncryptedString("5551234567"), "hash", false, false, null, null, null, false,
                true, legacyAmount, legacyRateType, false, Guest.GuestType.INDIVIDUAL, "", LocalDateTime.now(), LocalDateTime.now())
    }

    private static Guest regularGuest() {
        new Guest(7, new EncryptedString("James"), new EncryptedString("Reece"), new EncryptedString("james@example.com"),
                "hash", new EncryptedString("5551234567"), "hash", false, false, null, null, null, false,
                false, null, Rate.RateType.NIGHTLY, true, Guest.GuestType.INDIVIDUAL, "", LocalDateTime.now(), LocalDateTime.now())
    }

    def "createReservation charges the guest's legacy price instead of the standard rate"() {
        given:
        def draft = new Reservation(0, 0, 7, null, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE,
                false, LocalDateTime.now(), LocalDateTime.now(), null, null)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.of(legacyPricedGuest())
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(50)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }

        when:
        reservationService.createReservation(draft, "token-1", [])

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(100)) == 0 }, _, "token-1",
                "james@example.com", _)
    }

    def "createReservation splits a WEEKLY_7 legacy price evenly across the stay instead of charging it per night"() {
        given:
        def draft = new Reservation(0, 0, 7, null, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 8),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.WEEKLY_7, 1, Reservation.Channel.PHONE,
                false, LocalDateTime.now(), LocalDateTime.now(), null, null)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "WEEKLY_7", 1, BigDecimal.valueOf(322.70), LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 1) >> Optional.of(rate)
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.of(legacyPricedGuest(BigDecimal.valueOf(322.70), Rate.RateType.WEEKLY_7))

        when:
        reservationService.createReservation(draft, "token-1", [])

        then:
        7 * folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(46.10)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(322.70)) == 0 }, _, "token-1",
                "james@example.com", _)
    }

    def "createReservation passes null customerEmail when the guest has none on file"() {
        given:
        def draft = new Reservation(0, 0, 7, null, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE,
                false, LocalDateTime.now(), LocalDateTime.now(), null, null)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }

        when:
        reservationService.createReservation(draft, "token-1", [])

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, _, _, "token-1", null, _)
    }

    def "createReservation posts staged extras before charging, so a PHONE booking's full-stay charge includes them"() {
        given:
        def draft = new Reservation(0, 0, 7, null, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE,
                false, LocalDateTime.now(), LocalDateTime.now(), null, null)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        folioService.addExtra(_, _, _) >>
                { Integer folioId, Integer extraId, Integer quantity -> new Folio(folioId, Folio.FolioStatus.OPEN, BigDecimal.valueOf(185), null, LocalDateTime.now(), LocalDateTime.now()) }

        when:
        reservationService.createReservation(draft, "token-1", [new FolioService.ExtraSelection(2, 1)])

        then:
        1 * folioService.addExtra(9, 2, 1) >>
                new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(185), null, LocalDateTime.now(), LocalDateTime.now())
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(185)) == 0 }, _, "token-1", _, _)
    }

    def "createReservation posts only the first room period and does not charge a PHONE booking that deferred payment to check-in"() {
        given:
        def draft = new Reservation(0, 0, 7, null, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE,
                false, LocalDateTime.now(), LocalDateTime.now(), null, null)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()

        when:
        reservationService.createReservation(draft, null, [])

        then:
        1 * folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(80), null, LocalDateTime.now(), LocalDateTime.now())
        0 * paymentService.chargeFullStay(_, _, _, _, _, _)
    }

    def "createReservation throws InvalidReservationException when the requested rate type doesn't match the tier for the stay length"() {
        given:
        // 3 nights is the NIGHTLY tier (1-4 nights), not WEEKLY_5
        def draft = new Reservation(0, 0, 7, null, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 4),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.WEEKLY_5, 1, Reservation.Channel.PHONE,
                false, LocalDateTime.now(), LocalDateTime.now(), null, null)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "WEEKLY_5", 1, BigDecimal.valueOf(325), LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_5, 1) >> Optional.of(rate)

        when:
        reservationService.createReservation(draft, "token-1", [])

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.save(_)
    }

    def "createReservation accepts a 6-night stay at the WEEKLY_5 tier, priced per night"() {
        given:
        def draft = new Reservation(0, 0, 7, null, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 7),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.WEEKLY_5, 1, Reservation.Channel.PHONE,
                false, LocalDateTime.now(), LocalDateTime.now(), null, null)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "WEEKLY_5", 1, BigDecimal.valueOf(325), LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_5, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()

        when:
        reservationService.createReservation(draft, "token-1", [])

        then:
        // 6 nights at 325 / 5 = 65.00 per night
        6 * folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(65)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(390)) == 0 }, _, "token-1", null, _)
    }

    def "createMultiRoomReservation creates a reservation per unit of quantity on one room line, sharing one folio, and charges the combined total for a PHONE booking"() {
        given:
        def rooms = [new CreateMultiRoomReservationRequest.RoomLine(2, 2)]
        def checkInDate = LocalDate.of(2026, 8, 1)
        def checkOutDate = LocalDate.of(2026, 8, 4)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()

        when:
        def result = reservationService.createMultiRoomReservation(7, rooms, checkInDate, checkOutDate,
                Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE, "token-1")

        then:
        result.size() == 2
        result.every { it.folioId() == 9 && it.roomTypeId() == 2 }
        // 3 nights x 2 rooms
        6 * folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(480)) == 0 }, _, "token-1", null)
    }

    def "createMultiRoomReservation creates one reservation per room type when the request lines span different room types"() {
        given:
        def rooms = [new CreateMultiRoomReservationRequest.RoomLine(2, 1), new CreateMultiRoomReservationRequest.RoomLine(3, 1)]
        def checkInDate = LocalDate.of(2026, 8, 1)
        def checkOutDate = LocalDate.of(2026, 8, 2)
        def queen = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def double_ = new RoomType(3, "DOUBLE", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(queen)
        roomTypeRepository.findById(3) >> Optional.of(double_)
        roomTypeAvailabilityRepository.isAvailableForRange(_, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()
        folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }

        when:
        def result = reservationService.createMultiRoomReservation(7, rooms, checkInDate, checkOutDate,
                Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE, "token-1")

        then:
        result.size() == 2
        result*.roomTypeId() as Set == [2, 3] as Set
        result.every { it.folioId() == 9 }
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(160)) == 0 }, _, "token-1", null)
    }

    def "createMultiRoomReservation still posts the full room charge to the shared folio for a WALK_IN booking, but doesn't charge a card or send an SMS confirmation"() {
        given:
        def rooms = [new CreateMultiRoomReservationRequest.RoomLine(2, 1)]
        def checkInDate = LocalDate.of(2026, 8, 1)
        def checkOutDate = LocalDate.of(2026, 8, 2)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        // smsConsent is true here specifically to prove the skip is driven by the WALK_IN channel filter, not by consent
        def guest = new Guest(7, new EncryptedString("James"), new EncryptedString("Reece"), new EncryptedString("james@example.com"),
                "hash", new EncryptedString("5551234567"), "hash", true, false, null, null, null, false,
                false, null, Rate.RateType.NIGHTLY, false, Guest.GuestType.INDIVIDUAL, "", LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.of(guest)

        when:
        reservationService.createMultiRoomReservation(7, rooms, checkInDate, checkOutDate,
                Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, null)

        then:
        1 * folioService.postCharge(_, "GUEST ROOM", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }) >>
                { Folio f, String d, BigDecimal amt -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        0 * paymentService.chargeFullStay(_, _, _, _, _)
        0 * smsService.sendConfirmation(_, _)
    }

    def "createMultiRoomReservation throws InvalidReservationException when no room lines are given"() {
        when:
        reservationService.createMultiRoomReservation(7, [], LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 2),
                Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE, "token-1")

        then:
        thrown(InvalidReservationException)
        0 * folioRepository.save(_)
        0 * reservationRepository.save(_)
    }

    def "settleWalkInStay charges the combined stay total for every reservation on the folio, via the online provider"() {
        given:
        def now = LocalDateTime.now()
        def res1 = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false, now, now, "123456", null)
        def res2 = new Reservation(2, 9, 7, 4, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false, now, now, "123457", null)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(160), null, now, now)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), now, now)

        folioRepository.findById(9) >> Optional.of(folio)
        reservationRepository.findByFolioId(9) >> [res1, res2]
        paymentService.isRoomPaymentSettled(9) >> false
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        guestRepository.findById(7) >> Optional.empty()
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()

        when:
        def result = reservationService.settleWalkInStay(9, "token-1")

        then:
        // 3 nights x 80 per reservation, across 2 reservations on the shared folio
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(480)) == 0 }, _, "token-1", null)
        result.id() == 9
    }

    def "settleWalkInStayTerminal resolves the paired device's token and charges the combined stay total via the card-present provider"() {
        given:
        def now = LocalDateTime.now()
        def res1 = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false, now, now, "123456", null)
        def res2 = new Reservation(2, 9, 7, 4, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false, now, now, "123457", null)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(160), null, now, now)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), now, now)
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, now, now, now)

        posDeviceRepository.findById(6) >> Optional.of(device)
        folioRepository.findById(9) >> Optional.of(folio)
        reservationRepository.findByFolioId(9) >> [res1, res2]
        paymentService.isRoomPaymentSettled(9) >> false
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        guestRepository.findById(7) >> Optional.empty()
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()

        when:
        def result = reservationService.settleWalkInStayTerminal(9, 6)

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(480)) == 0 }, _, "dev-token-1", null)
        result.id() == 9
    }

    def "settleWalkInStay prices an 11-night WEEKLY_7 stay via cumulative-rounding tiering, not a flat per-period multiply"() {
        // Regression test for #472: estimateStayAmount used to multiply the base rate by
        // nights/7 via integer division (11/7 = 1 period -> $362.70), instead of correctly tiering
        // via sumNightlyRateAmounts (-> $569.96, same figure the estimateTotal preview already got
        // right). This proves settlement now uses the same correct calculation as every other path.
        given:
        def now = LocalDateTime.now()
        def res = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 12),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.WEEKLY_7, 1, Reservation.Channel.WALK_IN, false, now, now, "123456", null)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, now, now)
        def rate = new Rate(1, "WEEKLY_7", 1, BigDecimal.valueOf(362.70), now, now)

        folioRepository.findById(9) >> Optional.of(folio)
        reservationRepository.findByFolioId(9) >> [res]
        paymentService.isRoomPaymentSettled(9) >> false
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 1) >> Optional.of(rate)
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        guestRepository.findById(7) >> Optional.empty()
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()

        when:
        reservationService.settleWalkInStay(9, "token-1")

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(569.96)) == 0 }, _, "token-1", null)
    }

    def "settleWalkInStay charges a Regular Guest the tiered base rate, ignoring an active seasonal override"() {
        given:
        def now = LocalDateTime.now()
        def res = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false, now, now, "123456", null)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, now, now)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), now, now)
        def override = new RateOverride(3, "NIGHTLY", 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                BigDecimal.valueOf(200), "Surge weekend", now, now)

        folioRepository.findById(9) >> Optional.of(folio)
        reservationRepository.findByFolioId(9) >> [res]
        paymentService.isRoomPaymentSettled(9) >> false
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        guestRepository.findById(7) >> Optional.of(regularGuest())
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.of(override)

        when:
        reservationService.settleWalkInStay(9, "token-1")

        then:
        // 2 nights at the plain $80 base rate, not the $200 override
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(160)) == 0 }, _, "token-1", "james@example.com")
    }

    def "estimateTotal uses the guest's legacy price when legacy pricing is enabled"() {
        given:
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.of(legacyPricedGuest())
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationService.estimateTotal(Rate.RateType.NIGHTLY, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3), 7)

        then:
        result.subtotal().compareTo(BigDecimal.valueOf(100)) == 0
    }

    def "estimateTotal uses the standard rate when no guestId is given"() {
        given:
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationService.estimateTotal(Rate.RateType.NIGHTLY, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3), null)

        then:
        0 * guestRepository.findById(_)
        result.subtotal().compareTo(BigDecimal.valueOf(160)) == 0
    }

    def "estimateTotal charges an active NIGHTLY rate override for the night it covers, and the base rate for the other nights"() {
        given:
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        // end_date is exclusive: Aug 2 -> Aug 3 covers exactly the Aug 2 night
        def override = new RateOverride(3, "NIGHTLY", 1, LocalDate.of(2026, 8, 2), LocalDate.of(2026, 8, 3),
                BigDecimal.valueOf(200), "One-night surge", LocalDateTime.now(), LocalDateTime.now())
        rateOverrideRepository.findActiveOverride(_, _, _) >> { String rt, int gc, LocalDate date ->
            date == LocalDate.of(2026, 8, 2) ? Optional.of(override) : Optional.empty()
        }

        when:
        // Aug 1 -> Aug 3: two nights, the 2nd (Aug 2) covered by the override
        def result = reservationService.estimateTotal(Rate.RateType.NIGHTLY, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3), null)

        then:
        result.subtotal().compareTo(BigDecimal.valueOf(280)) == 0
    }

    def "estimateTotal ignores rate overrides for a legacy-priced guest"() {
        given:
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.of(legacyPricedGuest())
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationService.estimateTotal(Rate.RateType.NIGHTLY, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3), 7)

        then:
        0 * rateOverrideRepository.findActiveOverride(_, _, _)
        result.subtotal().compareTo(BigDecimal.valueOf(100)) == 0
    }

    def "estimateTotal ignores an active seasonal rate override for a Regular Guest, charging the tier's base rate instead"() {
        given:
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.of(regularGuest())
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        // would otherwise apply to both nights if the guest weren't a Regular Guest
        def override = new RateOverride(3, "NIGHTLY", 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                BigDecimal.valueOf(200), "Surge weekend", LocalDateTime.now(), LocalDateTime.now())
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.of(override)

        when:
        def result = reservationService.estimateTotal(Rate.RateType.NIGHTLY, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3), 7)

        then:
        result.subtotal().compareTo(BigDecimal.valueOf(160)) == 0
    }

    def "estimateTotal tiers an active WEEKLY_7 rate override's flat total the same way the base rate is tiered"() {
        // The override's amount is a flat total for the WEEKLY_7 tier, same as rates.amount - it
        // must be split across nights via tieredAmount(), not charged in full on every night it
        // covers (that would price a weekly override as if it were a NIGHTLY one).
        given:
        def rate = new Rate(1, "WEEKLY_7", 1, BigDecimal.valueOf(362.70), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        // end_date is exclusive: Aug 1 -> Aug 2 covers exactly the first (Aug 1) night of the tier
        def override = new RateOverride(3, "WEEKLY_7", 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 2),
                BigDecimal.valueOf(420.00), "Holiday surge", LocalDateTime.now(), LocalDateTime.now())

        when:
        // Aug 1 -> Aug 8: exactly 7 nights, the 1st (Aug 1) covered by the override
        def result = reservationService.estimateTotal(Rate.RateType.WEEKLY_7, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 8), null)

        then:
        1 * rateOverrideRepository.findActiveOverride("WEEKLY_7", 1, LocalDate.of(2026, 8, 1)) >> Optional.of(override)
        6 * rateOverrideRepository.findActiveOverride("WEEKLY_7", 1, !LocalDate.of(2026, 8, 1)) >> Optional.empty()
        // night 0's tiered share of the 420.00 override is 60.00 (420.00 * 1/7); the remaining
        // 6 nights keep the base rate's tiered share, 310.89 (362.70 - its own night-0 share of 51.81).
        result.subtotal().compareTo(BigDecimal.valueOf(370.89)) == 0
    }

    def "estimateTotal sums exactly to a WEEKLY_7 rate that doesn't divide evenly, over exactly 7 nights"() {
        // 362.70 / 7 = 51.8142857... - rounding that per-night amount to 51.81 and multiplying by
        // 7 undershoots the flat rate by 3 cents (362.67). Cumulative rounding must land exactly
        // on the stated rate for a stay of exactly the tier's length.
        given:
        def rate = new Rate(1, "WEEKLY_7", 1, BigDecimal.valueOf(362.70), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationService.estimateTotal(Rate.RateType.WEEKLY_7, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 8), null)

        then:
        result.subtotal().compareTo(BigDecimal.valueOf(362.70)) == 0
    }

    def "estimateTotal distributes a WEEKLY_7 rate's rounding across an 11-night stay without losing pennies"() {
        given:
        def rate = new Rate(1, "WEEKLY_7", 1, BigDecimal.valueOf(362.70), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationService.estimateTotal(Rate.RateType.WEEKLY_7, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 12), null)

        then:
        result.subtotal().compareTo(BigDecimal.valueOf(569.96)) == 0
    }

    def "estimateTotal sums exactly to a WEEKLY_5 rate that doesn't divide evenly, over exactly 5 nights"() {
        // 272.13 / 5 = 54.426 - rounding that per-night amount to 54.43 and multiplying by 5
        // overshoots the flat rate by 2 cents (272.15). Same class of bug as WEEKLY_7, opposite
        // rounding direction - cumulative rounding must still land exactly on the stated rate.
        given:
        def rate = new Rate(1, "WEEKLY_5", 1, BigDecimal.valueOf(272.13), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_5, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationService.estimateTotal(Rate.RateType.WEEKLY_5, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 6), null)

        then:
        result.subtotal().compareTo(BigDecimal.valueOf(272.13)) == 0
    }

    def "estimateTotal distributes a WEEKLY_5 rate's rounding across a 6-night stay without losing pennies"() {
        given:
        def rate = new Rate(1, "WEEKLY_5", 1, BigDecimal.valueOf(272.13), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_5, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationService.estimateTotal(Rate.RateType.WEEKLY_5, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 7), null)

        then:
        result.subtotal().compareTo(BigDecimal.valueOf(326.56)) == 0
    }

    def "estimateTotalWithExtras adds the priced extras to the room subtotal"() {
        given:
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        rateOverrideRepository.findActiveOverride(_, _, _) >> Optional.empty()
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        def selections = [new FolioService.ExtraSelection(2, 1)]
        folioService.priceExtras(selections, 2) >> BigDecimal.valueOf(50)

        when:
        def result = reservationService.estimateTotalWithExtras(Rate.RateType.NIGHTLY, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3), null, selections)

        then:
        result.subtotal().compareTo(BigDecimal.valueOf(210)) == 0
        result.total().compareTo(BigDecimal.valueOf(210)) == 0
    }

    def "assignRoom assigns an available room to a CONFIRMED reservation without checking it in"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def room = availableRoom()
        def updated = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)

        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(updated)]
        roomRepository.findById(5) >> Optional.of(room)
        roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 10), 1) >> [room]

        when:
        def result = reservationService.assignRoom(1, 5)

        then:
        1 * reservationRepository.moveRoom(1, 5, 2)
        result.status() == Reservation.ReservationStatus.CONFIRMED
        0 * paymentService.chargeFullStay(*_)
        0 * lockPasscodeService.issuePasscode(*_)
    }

    def "assignRoom moves a CONFIRMED reservation to a room of a different type, e.g. when the room type is changed on edit"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def newRoom = new Room(6, 202, 4, Room.RoomStatus.AVAILABLE, null, null, LocalDateTime.now(), LocalDateTime.now())
        def updated = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)

        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(updated)]
        roomRepository.findById(6) >> Optional.of(newRoom)
        roomRepository.findAvailableOfType(4, LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 10), 1) >> [newRoom]

        when:
        reservationService.assignRoom(1, 6)

        then:
        // room_type_id follows the new room's actual type (4), not the reservation's old type (2)
        1 * reservationRepository.moveRoom(1, 6, 4)
    }

    def "assignRoom throws InvalidReservationException when the reservation isn't CONFIRMED"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        reservationRepository.findById(1) >> Optional.of(res)

        when:
        reservationService.assignRoom(1, 5)

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.moveRoom(*_)
    }

    def "assignRoom throws NoRoomAvailableException when the requested room isn't available for the stay"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def room = availableRoom()
        reservationRepository.findById(1) >> Optional.of(res)
        roomRepository.findById(5) >> Optional.of(room)
        roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 10), 1) >> []

        when:
        reservationService.assignRoom(1, 5)

        then:
        thrown(NoRoomAvailableException)
        0 * reservationRepository.moveRoom(*_)
    }

    def "assignRoom throws ReservationNotFoundException when the reservation doesn't exist"() {
        given:
        reservationRepository.findById(99) >> Optional.empty()

        when:
        reservationService.assignRoom(99, 5)

        then:
        thrown(ReservationNotFoundException)
    }

    def "moveRoom relocates a CHECKED_IN guest to a new room of the same type, revoking the old passcode and issuing a new one"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def newRoom = availableRoom()
        def moved = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)

        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(moved)]
        roomRepository.findById(5) >> Optional.of(newRoom)
        roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 13), _, 1) >> [newRoom]
        guestRepository.findById(7) >> Optional.empty()
        lockPasscodeService.issuePasscode(moved, newRoom) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        when:
        def result = reservationService.moveRoom(1, 5)

        then:
        1 * lockPasscodeService.revokePasscodes(1)
        1 * reservationRepository.moveRoom(1, 5, 2)
        result.status() == Reservation.ReservationStatus.CHECKED_IN
    }

    def "moveRoom updates the reservation's room type to match the new room when moving across types"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def newRoom = new Room(6, 202, 4, Room.RoomStatus.AVAILABLE, null, null, LocalDateTime.now(), LocalDateTime.now())
        def moved = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)

        reservationRepository.findById(1) >>> [Optional.of(res), Optional.of(moved)]
        roomRepository.findById(6) >> Optional.of(newRoom)
        roomRepository.findAvailableOfType(4, LocalDate.of(2026, 7, 13), _, 1) >> [newRoom]
        guestRepository.findById(7) >> Optional.empty()
        lockPasscodeService.issuePasscode(moved, newRoom) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        when:
        reservationService.moveRoom(1, 6)

        then:
        // room_type_id follows the new room's actual type (4), not the reservation's old type (2)
        1 * reservationRepository.moveRoom(1, 6, 4)
    }

    def "moveRoom throws InvalidReservationException when the reservation isn't CHECKED_IN"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        reservationRepository.findById(1) >> Optional.of(res)

        when:
        reservationService.moveRoom(1, 5)

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.moveRoom(*_)
    }

    def "moveRoom throws InvalidReservationException when moving to the room the guest is already in"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        reservationRepository.findById(1) >> Optional.of(res)

        when:
        reservationService.moveRoom(1, 3)

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.moveRoom(*_)
    }

    def "moveRoom throws NoRoomAvailableException when the target room isn't actually available"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def newRoom = availableRoom()

        reservationRepository.findById(1) >> Optional.of(res)
        roomRepository.findById(5) >> Optional.of(newRoom)
        roomRepository.findAvailableOfType(2, LocalDate.of(2026, 7, 13), _, 1) >> []

        when:
        reservationService.moveRoom(1, 5)

        then:
        thrown(NoRoomAvailableException)
        0 * lockPasscodeService.revokePasscodes(_)
        0 * reservationRepository.moveRoom(*_)
    }

    def "moveRoom throws ReservationNotFoundException when the reservation doesn't exist"() {
        given:
        reservationRepository.findById(99) >> Optional.empty()

        when:
        reservationService.moveRoom(99, 5)

        then:
        thrown(ReservationNotFoundException)
    }
}
