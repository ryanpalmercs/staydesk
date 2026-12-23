package com.staydesk.reservation

import com.staydesk.audit.AuditAction
import com.staydesk.model.ManagerApprovalRecord
import com.staydesk.audit.AuditService
import com.staydesk.exception.CardPresentRecordOnlyDisabledException
import com.staydesk.exception.DateConflictException
import com.staydesk.exception.InvalidReservationException
import com.staydesk.exception.StayAlreadySettledException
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
import com.staydesk.model.request.CreateMultiRoomReservationRequest
import com.staydesk.provider.ProviderFactory
import com.staydesk.repository.*
import com.staydesk.security.PiiCipher
import com.staydesk.reservation.pricing.CurrentRulesStayPricing
import com.staydesk.reservation.pricing.StayPricing
import com.staydesk.reservation.pricing.StayRequest
import com.staydesk.exception.CannotCancelException
import com.staydesk.model.PropertySetting
import com.staydesk.exception.ManagerApprovalDeniedException
import com.staydesk.payment.PaymentSource
import com.staydesk.payment.PaymentSourceResolver
import com.staydesk.service.ManagerApprovalService
import com.staydesk.service.PaymentService
import com.staydesk.service.FolioService
import com.staydesk.service.SmsService
import com.staydesk.service.EmailService
import com.staydesk.service.LockPasscodeService
import com.staydesk.service.PaymentCredentialService
import com.staydesk.service.HousekeepingService
import com.staydesk.service.PropertySettingsService
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Unroll

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.LocalDateTime
import java.util.UUID

class ReservationLifecycleSpec extends Specification {

    AuditService auditService = Mock()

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

    StayCharges stayCharges = Mock()

    // Real pricing rules over the mocked rate/override/guest repositories, so pricing stubs still
    // produce real numbers; folio posting is checked as StayCharges interactions.
    StayPricing stayPricing = new CurrentRulesStayPricing(rateRepository, rateOverrideRepository, guestRepository)

    PropertySettingsService propertySettingsService = Mock()
    ManagerApprovalService managerApprovalService = Mock()

    /** A clock a test can move. Defaults to 2026-07-13, the checkout day of reservation()'s stay. */
    static class TestClock extends Clock {
        static final ZoneId MOTEL = ZoneId.of("America/Chicago")
        Instant now = LocalDate.of(2026, 7, 13).atTime(12, 0).atZone(MOTEL).toInstant()
        ZoneId getZone() { MOTEL }
        Clock withZone(ZoneId zone) { this }
        Instant instant() { now }
        void setToday(LocalDate date) { now = date.atTime(12, 0).atZone(MOTEL).toInstant() }
    }

    TestClock clock = new TestClock()

    // The real resolver over the mocked provider factory and device repository.
    PaymentSourceResolver paymentSourceResolver = new PaymentSourceResolver(providerFactory, posDeviceRepository)

    @Subject
    ReservationLifecycle reservationLifecycle = new ReservationLifecycle(reservationRepository, roomRepository,
            roomTypeRepository, roomTypeAvailabilityRepository, folioRepository, stayPricing, stayCharges, paymentService,
            guestRepository, smsService, emailService, lockPasscodeService, paymentSourceResolver, paymentCredentialService,
            reusablePaymentCredentialRepository, housekeepingService, propertySettingsService, managerApprovalService, clock, auditService)

    // Spock matches setup() stubs before a test's given: stubs, so these defaults read fields a
    // test can set instead of being fixed values.
    List<RateOverride> activeOverrides = []
    BigDecimal perNightExtras = BigDecimal.ZERO

    // What the guest has paid toward folio 9. The balance calls are derived from it, as the real
    // PaymentService does, so they always agree with each other (PaymentServiceSpec covers the
    // real arithmetic).
    BigDecimal paid = BigDecimal.ZERO

    def setup() {
        rateOverrideRepository.findOverlapping(*_) >> { activeOverrides }
        stayCharges.perNightExtrasPerNight(_) >> { perNightExtras }
        paymentService.amountPaid(_) >> { paid }
        paymentService.hasPaid(_) >> { paid.signum() > 0 }
        paymentService.balanceDue(_) >> { Folio f -> (f.total() - paid).max(BigDecimal.ZERO) }
        paymentService.overpayment(_) >> { Folio f -> (paid - f.total()).max(BigDecimal.ZERO) }
        // Repricing hands back the reservation's folio as the test stubbed it.
        stayCharges.reprice(_) >> { Reservation r -> onReprice(r) }
        stayCharges.repriceIfActive(_) >> { Reservation r -> Optional.ofNullable(folioOf(r)) }
    }

    Closure<Folio> onReprice = { Reservation r -> folioOf(r) }

    /** Folio 9 as it stands after a change, totalling {@code total}. */
    private static Folio folioTotalling(BigDecimal total) {
        new Folio(9, Folio.FolioStatus.OPEN, total, null, LocalDateTime.now(), LocalDateTime.now())
    }

    private static Reservation stay(LocalDate checkIn, LocalDate checkOut, Reservation.ReservationStatus status,
                                    Rate.RateType rateType = Rate.RateType.NIGHTLY, int guestCount = 1) {
        new Reservation(1, 9, 7, 3, 2, checkIn, checkOut, status, null, null, rateType, guestCount, Reservation.Channel.WALK_IN, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null)
    }

    private Folio folioOf(Reservation r) {
        // An unstubbed Mock returns null rather than Optional.empty().
        Optional<Folio> byId = folioRepository.findById(r.folioId())
        if (byId?.isPresent()) {
            return byId.get()
        }
        folioRepository.getFolioByReservationId(r.id())?.orElse(null)
    }

    private static Reservation reservation(Reservation.ReservationStatus status, Reservation.Channel channel,
                                           Rate.RateType rateType = Rate.RateType.NIGHTLY) {
        new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                status, null, null, rateType, 1, channel, false, LocalDateTime.now(), LocalDateTime.now(), "123456", null)
    }

    private static ReusablePaymentCredential credential(LocalDateTime expiresAt = null) {
        new ReusablePaymentCredential(4, 9, 1, "authorizenet", "cust-1", "tok-1", "4242",
                false, null, expiresAt, LocalDateTime.now(), LocalDateTime.now())
    }

    private static Room availableRoom() {
        new Room(5, 101, 2, Room.RoomStatus.AVAILABLE, null, null, LocalDateTime.now(), LocalDateTime.now())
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

    // ---------- cancellation policy ----------

    private Folio openFolio(BigDecimal total = BigDecimal.valueOf(240)) {
        new Folio(9, Folio.FolioStatus.OPEN, total, null, LocalDateTime.now(), LocalDateTime.now())
    }

    private Reservation stubCancellable(boolean paid, Folio folio) {
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE)
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.findById(9) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        guestRepository.findById(7) >> Optional.empty()
        this.paid = paid ? folio.total() : BigDecimal.ZERO
        reservationRepository.existsOtherActiveByFolioId(9, 1) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        res
    }

    // ---------- early departure ----------

    private Reservation stubCheckedOutable(Folio folio) {
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN)
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.findById(9) >> Optional.of(folio)
        folioRepository.save(_) >> { Folio f -> f }
        reservationRepository.existsOtherActiveByFolioId(9, 1) >> false
        paymentService.requiresManualCapture(_) >> false
        res
    }

    // ---------- manager-approved shortening ----------

    private static final UUID FRONT_DESK = UUID.fromString("00000000-0000-0000-0000-0000000000fd")

    private static final ManagerApprovalService.ManagerApproval APPROVAL =
            new ManagerApprovalService.ManagerApproval(UUID.fromString("00000000-0000-0000-0000-0000000000aa"), "manager1")

    private Reservation stubShortenable(Reservation.ReservationStatus status, boolean paid, Folio folio) {
        def res = reservation(status, Reservation.Channel.PHONE)
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.findById(9) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        guestRepository.findById(7) >> Optional.empty()
        this.paid = paid ? folio.total() : BigDecimal.ZERO
        reservationRepository.save(_) >> { Reservation r -> r }
        res
    }

    def "marks a CONFIRMED PHONE reservation as NO_SHOW, refunds all but first night, and closes the folio"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        folioRepository.findById(9) >> Optional.of(folio)
        paid = 240.00
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.markNoShow(1)

        then: "the first night (80) stays on the folio and the other 160 paid is refunded"
        1 * stayCharges.forfeitFirstNight(res) >> folioTotalling(80.00)
        1 * paymentService.refundOverpayment({ it.total() == 80.00 })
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
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        folioRepository.findById(9) >> Optional.of(folio)
        paid = 240.00
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.markNoShow(1)

        then: "the first night (80) stays on the folio and the other 160 paid is refunded"
        1 * stayCharges.forfeitFirstNight(res) >> folioTotalling(80.00)
        1 * paymentService.refundOverpayment({ it.total() == 80.00 })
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
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.markNoShow(1)

        then:
        1 * stayCharges.removeStay(res) >> folio
        0 * stayCharges.forfeitFirstNight(_)
        0 * paymentService.refundOverpayment(_)
        0 * paymentService.refund(*_)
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
        reservationRepository.existsOtherActiveByFolioId(9, 1) >> true
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.markNoShow(1)

        then:
        1 * stayCharges.removeStay(res) >> folio
        0 * paymentService.refundOverpayment(_)
        0 * paymentService.cancelOpenHolds(_)
        0 * folioRepository.closeFolio(_)
        result.status() == Reservation.ReservationStatus.NO_SHOW
    }

    @Unroll
    def "throws InvalidReservationException when status is #status"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(status, Reservation.Channel.PHONE))

        when:
        reservationLifecycle.markNoShow(1)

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
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        folioRepository.findById(9) >> Optional.empty()
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.markNoShow(1)

        then:
        0 * paymentService.refundOverpayment(_)
        0 * folioRepository.closeFolio(_)
        result.status() == Reservation.ReservationStatus.NO_SHOW
    }

    def "cancelReservation refunds only what was paid for this reservation and leaves the folio open when a sibling reservation on the same folio is still active"() {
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
        clock.today = LocalDate.of(2026, 7, 1)   // well ahead of the 7/10 check-in
        paid = 400.00   // both rooms paid together: this one (240) and the sibling (160)

        when:
        def result = reservationLifecycle.cancelReservation(1)

        then: "this room's nights come off, leaving the sibling's 160; the 240 paid beyond that is refunded"
        1 * stayCharges.removeStay(res) >> folioTotalling(160.00)
        1 * paymentService.refundOverpayment({ it.total() == 160.00 })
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
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        folioService.postCharge(_, _, _) >> folio
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture(_) >> true

        when:
        reservationLifecycle.checkOut(1)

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
        folioRepository.findById(9) >> Optional.of(folio)
        guestRepository.findById(7) >> Optional.empty()
        folioService.postCharge(_, _, _) >> folio
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture(_) >> true

        when:
        reservationLifecycle.checkOut(1)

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
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture(_) >> true

        when:
        reservationLifecycle.checkOut(1)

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
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture({ it.id() == 9 }) >> false

        when:
        reservationLifecycle.checkOut(1)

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
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture({ it.id() == 9 }) >> true

        when:
        reservationLifecycle.checkOut(1)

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
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture({ it.id() == 9 }) >> false

        when:
        reservationLifecycle.checkOut(1)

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
        folioRepository.save(_) >> { Folio f -> f }
        paymentService.requiresManualCapture({ it.id() == 9 }) >> true

        when:
        reservationLifecycle.checkOut(1)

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
        folioRepository.save(_) >> { Folio f -> f }
        // a sibling multi-room reservation on the same folio is still CONFIRMED/CHECKED_IN
        reservationRepository.existsOtherActiveByFolioId(9, 1) >> true

        when:
        reservationLifecycle.checkOut(1)

        then:
        0 * paymentService.requiresManualCapture(_)
        0 * paymentService.capture(_)
        0 * folioRepository.save({ Folio f -> f.status() == Folio.FolioStatus.CLOSED })
        0 * paymentCredentialService.scheduleExpiry(_, _)
    }

    def "extendStay charges the difference between the two stays' quotes when the extension crosses into the weekly tier, and updates checkOutDate"() {
        given: "3 nights at 80 (240) extended to 7 nights at the weekly 350"
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 17), LocalDate.of(2026, 7, 13)) >> []
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 1) >> Optional.of(new Rate(2, "WEEKLY_7", 1, BigDecimal.valueOf(350), LocalDateTime.now(), LocalDateTime.now()))
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [credential()]
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 17), new PaymentSource.CardOnFile())

        then: "the folio is repriced as the 7-night stay"
        1 * stayCharges.reprice({ it.checkOutDate() == LocalDate.of(2026, 7, 17) && it.rateType() == Rate.RateType.WEEKLY_7 }) >> folio
        1 * paymentService.chargeStoredCredential({ it.id() == 9 }, { it.id() == 4 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(110)) == 0 }, _, _)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 17)
        result.reservation().checkInDate() == LocalDate.of(2026, 7, 10)
        result.reservation().rateType() == Rate.RateType.WEEKLY_7
        result.amountCharged().compareTo(BigDecimal.valueOf(110)) == 0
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
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [credential()]
        perNightExtras = BigDecimal.valueOf(25)
        folioService.postCharge(_, "PET FEE", { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(25)) == 0 }, 2, 1) >>
                { Folio f, String d, BigDecimal amt, Integer extraId, Integer qty -> new Folio(f.id(), f.status(), f.total().add(amt), f.paidAt(), f.createdAt(), LocalDateTime.now()) }
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        guestRepository.findById(7) >> Optional.empty()
        perNightExtras = BigDecimal.valueOf(25)
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        when:
        def result = reservationLifecycle.estimateExtendStayCharge(1, LocalDate.of(2026, 7, 14))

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
        reservationLifecycle.estimateExtendStayCharge(1, LocalDate.of(2026, 7, 20))

        then:
        thrown(InvalidReservationException)
    }

    def "extendStay throws InvalidReservationException when the reservation isn't CHECKED_IN"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN)
        reservationRepository.findById(1) >> Optional.of(res)

        when:
        reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 20), new PaymentSource.CardOnFile())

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
        reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 13), new PaymentSource.CardOnFile())

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.save(_)
        0 * paymentService.chargeStoredCredential(*_)
    }

    def "extendStay reprices the original nights into the new tier, not just the added nights, when the extension crosses into a longer-stay tier"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        def weekly5Rate = new Rate(2, "WEEKLY_5", 1, BigDecimal.valueOf(325), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        reservationRepository.findOverlapping(3, LocalDate.of(2026, 7, 16), LocalDate.of(2026, 7, 13)) >> []
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        // 3 nights at NIGHTLY (240) become 6 nights at WEEKLY_5 (325 * 6/5 = 390): the charge is the
        // difference between the two stays, 150, which credits the original nights' tier drop.
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_5, 1) >> Optional.of(weekly5Rate)
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [credential()]
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 16), new PaymentSource.CardOnFile())

        then:
        // 390 - 240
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
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [credential()]
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 16), new PaymentSource.CardOnFile())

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
        reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        guestRepository.findById(7) >> Optional.of(regularGuest())
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [credential()]
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> []

        when:
        reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        guestRepository.findById(7) >> Optional.empty()
        reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(9) >> [recordOnlyCredential]

        when:
        reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        guestRepository.findById(7) >> Optional.empty()
        providerFactory.getCardPresentProviderName() >> "elavon_cpi"
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.Terminal(6))

        then:
        1 * paymentService.chargeCardPresent({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }, "elavon_cpi", "dev-token-1", _, _)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 14)
        result.amountCharged().compareTo(BigDecimal.valueOf(80)) == 0
    }

    def "extendStayTerminal throws PosDeviceNotFoundException when the given device doesn't resolve"() {
        given:
        posDeviceRepository.findById(6) >> Optional.empty()

        when:
        reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 16), new PaymentSource.Terminal(6))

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
        guestRepository.findById(7) >> Optional.empty()
        providerFactory.getCardPresentProviderName() >> "elavon_cpi_manual"
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.Terminal(null))

        then:
        1 * paymentService.chargeCardPresent({ it.id() == 9 }, _, "elavon_cpi_manual", "no-device-record-only", _, _)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 14)
        0 * posDeviceRepository.findById(_)
    }

    def "extendStayTerminal throws CardPresentRecordOnlyDisabledException when no device is given and record-only is disabled"() {
        given:
        providerFactory.isCardPresentRecordOnly() >> false

        when:
        reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 16), new PaymentSource.Terminal(null))

        then:
        thrown(CardPresentRecordOnlyDisabledException)
        0 * reservationRepository.findById(_)
        0 * paymentService.chargeCardPresent(*_)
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
        guestRepository.findById(7) >> Optional.empty()
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(315), null, LocalDateTime.now(), LocalDateTime.now()))
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)


        when:
        reservationLifecycle.checkIn(1, 5, new PaymentSource.Card("cred-1"), new PaymentSource.Card("token-1"))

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
        guestRepository.findById(7) >> Optional.empty()
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        paid = folio.total()

        when:
        reservationLifecycle.checkIn(1, 5, new PaymentSource.Card("cred-1"), new PaymentSource.Card("token-1"))

        then:
        0 * folioService.postCharge(_, _, _)
        0 * paymentService.chargeFullStay(*_)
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
        guestRepository.findById(7) >> Optional.empty()
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(315), null, LocalDateTime.now(), LocalDateTime.now()))
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)


        when:
        reservationLifecycle.checkIn(1, 5, new PaymentSource.Terminal(6), new PaymentSource.Terminal(6))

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
        guestRepository.findById(7) >> Optional.empty()
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        paid = folio.total()

        when:
        reservationLifecycle.checkIn(1, 5, new PaymentSource.Terminal(6), new PaymentSource.Terminal(6))

        then:
        0 * folioService.postCharge(_, _, _)
        0 * paymentService.chargeFullStay(*_)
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
        guestRepository.findById(7) >> Optional.empty()
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(160), null, LocalDateTime.now(), LocalDateTime.now()))
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)


        when:
        reservationLifecycle.checkIn(1, 5, new PaymentSource.Card("cred-1"), new PaymentSource.Card("token-1"))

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
        guestRepository.findById(7) >> Optional.empty()
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        paid = folio.total()

        when:
        reservationLifecycle.checkIn(1, 5, new PaymentSource.Terminal(6), new PaymentSource.Terminal(6))

        then:
        0 * folioService.postCharge(_, _, _)
        0 * paymentService.chargeFullStay(*_)
    }

    def "cancelling a paid stay at least the window ahead of check-in takes the nights off and refunds the share in full"() {
        given: "check-in is 7/10; today is 7/08, exactly 2 days out"
        def folio = openFolio()
        def res = stubCancellable(true, folio)
        clock.today = LocalDate.of(2026, 7, 8)

        when:
        def result = reservationLifecycle.cancelReservation(1)

        then:
        1 * stayCharges.removeStay(res) >> folioTotalling(0)
        0 * stayCharges.forfeitFirstNight(_)
        1 * paymentService.refundOverpayment({ it.total() == 0 })   // all 240 paid comes back
        1 * paymentService.releaseHolds({ it.id() == 9 })
        0 * paymentService.cancelOpenHolds(_)
        1 * folioRepository.closeFolio(9)
        result.status() == Reservation.ReservationStatus.CANCELLED
    }

    def "cancelling a paid stay inside the window forfeits the first night and refunds the rest"() {
        given: "check-in is 7/10; today is 7/09, 1 day out"
        def folio = openFolio()
        def res = stubCancellable(true, folio)
        clock.today = LocalDate.of(2026, 7, 9)

        when:
        reservationLifecycle.cancelReservation(1)

        then:
        1 * stayCharges.forfeitFirstNight(res) >> folioTotalling(80.00)
        0 * stayCharges.removeStay(_)
        1 * paymentService.refundOverpayment({ it.total() == 80.00 })   // 240 paid, 80 kept: 160 back
        1 * paymentService.releaseHolds({ it.id() == 9 })
        0 * paymentService.cancelOpenHolds(_)
        1 * folioRepository.closeFolio(9)
    }

    def "the cancellation window comes from the cancellation_window_days setting"() {
        given: "a 5-day window makes 7/08 (2 days out) a late cancellation"
        def folio = openFolio()
        def res = stubCancellable(true, folio)
        clock.today = LocalDate.of(2026, 7, 8)
        propertySettingsService.getProperty("cancellation_window_days") >> new PropertySetting("cancellation_window_days", "5", LocalDateTime.now(), LocalDateTime.now())

        when:
        reservationLifecycle.cancelReservation(1)

        then:
        1 * stayCharges.forfeitFirstNight(res) >> folio
        0 * stayCharges.removeStay(_)
    }

    @Unroll
    def "cancelling an unpaid stay takes the nights off and charges nothing (today #today)"() {
        given:
        def folio = openFolio()
        def res = stubCancellable(false, folio)
        clock.today = today

        when:
        reservationLifecycle.cancelReservation(1)

        then:
        1 * stayCharges.removeStay(res) >> folio
        0 * stayCharges.forfeitFirstNight(_)
        0 * paymentService.refundOverpayment(_)
        1 * paymentService.cancelOpenHolds(folio)
        1 * folioRepository.closeFolio(9)

        where:
        today << [LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 9)]
    }

    @Unroll
    def "cancelReservation refuses a #status reservation"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(status, Reservation.Channel.PHONE))

        when:
        reservationLifecycle.cancelReservation(1)

        then:
        thrown(CannotCancelException)
        0 * stayCharges._
        0 * reservationRepository.save(_)

        where:
        status << [Reservation.ReservationStatus.CHECKED_IN, Reservation.ReservationStatus.CHECKED_OUT,
                   Reservation.ReservationStatus.CANCELLED, Reservation.ReservationStatus.NO_SHOW]
    }

    def "checking out before the checkout date keeps the unused nights as non-refundable and records the actual departure"() {
        given: "a 7/10 - 7/13 stay checking out on 7/11"
        def folio = openFolio()
        def res = stubCheckedOutable(folio)
        clock.today = LocalDate.of(2026, 7, 11)

        when:
        reservationLifecycle.checkOut(1)

        then:
        1 * stayCharges.departEarly(res, 1) >> folio
        0 * stayCharges.reprice(_)
        1 * reservationRepository.updateCheckOutDate(1, LocalDate.of(2026, 7, 11))
    }

    def "checking out on the checkout date reprices normally and leaves the dates alone"() {
        given:
        def folio = openFolio()
        def res = stubCheckedOutable(folio)

        when:
        reservationLifecycle.checkOut(1)

        then:
        1 * stayCharges.reprice(res) >> folio
        0 * stayCharges.departEarly(*_)
        0 * reservationRepository.updateCheckOutDate(*_)
    }

    def "checking out closes the record-only incidentals placeholders"() {
        given:
        def folio = openFolio()
        stubCheckedOutable(folio)

        when:
        reservationLifecycle.checkOut(1)

        then:
        1 * paymentService.closeRecordOnlyHolds({ it.id() == 9 && it.status() == Folio.FolioStatus.CLOSED })
    }

    def "shortenStay with a manager's approval reprices to the new dates, refunds the removed nights and extras, and records who asked and who approved"() {
        given: "a paid 7/10 - 7/13 booking (3 x 80) with a 25/night pet fee, shortened to 7/12"
        def folio = openFolio(315.00)
        stubShortenable(Reservation.ReservationStatus.CONFIRMED, true, folio)
        clock.today = LocalDate.of(2026, 7, 1)

        when:
        def result = reservationLifecycle.shortenStay(1, LocalDate.of(2026, 7, 12), FRONT_DESK, "manager1", "1234")

        then: "315 paid; the two remaining nights and pet fees total 210"
        1 * managerApprovalService.approve(FRONT_DESK, "manager1", "1234") >> APPROVAL
        1 * stayCharges.reprice({ it.checkOutDate() == LocalDate.of(2026, 7, 12) }) >> folioTotalling(210.00)
        1 * managerApprovalService.record(APPROVAL, FRONT_DESK, "SHORTEN_STAY", 1, 9, { it.compareTo(BigDecimal.valueOf(105)) == 0 }, _)

        then: "the 105 paid beyond the shorter stay goes back last, after everything else is saved"
        1 * paymentService.refund({ it.total() == 210.00 }, { it.compareTo(BigDecimal.valueOf(105)) == 0 })

        and:
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 12)
        result.amountRefunded().compareTo(BigDecimal.valueOf(105)) == 0
    }

    def "shortenStay on an unpaid booking reprices and records the approval but refunds nothing"() {
        given:
        def folio = openFolio()
        stubShortenable(Reservation.ReservationStatus.CONFIRMED, false, folio)
        clock.today = LocalDate.of(2026, 7, 1)

        when:
        def result = reservationLifecycle.shortenStay(1, LocalDate.of(2026, 7, 12), FRONT_DESK, "manager1", "1234")

        then:
        1 * managerApprovalService.approve(FRONT_DESK, _, _) >> APPROVAL
        0 * paymentService.refund(*_)
        1 * managerApprovalService.record(APPROVAL, FRONT_DESK, "SHORTEN_STAY", 1, 9, BigDecimal.ZERO, _)
        result.amountRefunded() == BigDecimal.ZERO
    }

    def "shortenStay changes nothing when the manager approval is denied"() {
        given:
        stubShortenable(Reservation.ReservationStatus.CHECKED_IN, true, openFolio())
        clock.today = LocalDate.of(2026, 7, 11)

        when:
        reservationLifecycle.shortenStay(1, LocalDate.of(2026, 7, 12), FRONT_DESK, "frontdesk", "0000")

        then:
        1 * managerApprovalService.approve(FRONT_DESK, "frontdesk", "0000") >> { throw new ManagerApprovalDeniedException() }
        thrown(ManagerApprovalDeniedException)
        0 * stayCharges._
        0 * reservationRepository.save(_)
        0 * paymentService.refund(*_)
        0 * managerApprovalService.record(*_)
    }

    @Unroll
    def "shortenStay refuses a checkout of #newCheckOut (stay 7/10 - 7/13, today 7/12, checked in) before asking for approval"() {
        given:
        stubShortenable(Reservation.ReservationStatus.CHECKED_IN, true, openFolio())
        clock.today = LocalDate.of(2026, 7, 12)

        when:
        reservationLifecycle.shortenStay(1, newCheckOut, FRONT_DESK, "manager1", "1234")

        then:
        thrown(InvalidReservationException)
        0 * managerApprovalService._

        where:
        newCheckOut << [LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 11)]
    }

    // ---------- payment sources ----------

    def "extendStay doesn't take a newly entered online card"() {
        when:
        reservationLifecycle.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.Card("tok-1"))

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository._
        0 * stayCharges._
        0 * paymentService._
    }

    def "checkIn without a room payment is refused up front when the room isn't paid yet"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.ONLINE))
        folioRepository.findById(9) >> Optional.of(openFolio())

        when:
        reservationLifecycle.checkIn(1, 3, new PaymentSource.Card("incidentals-tok"), null)

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.assignRoom(*_)
        0 * reservationRepository.updateReservationStatusToCheckedIn(*_)
        0 * stayCharges._
        0 * paymentService.createIncidentalHold(*_)
    }

    // ---------- audit trail (#507) ----------

    def "a cancellation is recorded with what was refunded and whether the first night was forfeited"() {
        given:
        def res = stubCancellable(true, openFolio())
        clock.today = LocalDate.of(2026, 7, 1)
        stayCharges.removeStay(res) >> folioTotalling(0)
        paymentService.refundOverpayment(_) >> 240.00

        when:
        reservationLifecycle.cancelReservation(1)

        then:
        1 * auditService.record({ it.action() == AuditAction.CANCELLED && it.reservationId() == 1 && it.amount() == 240.00 &&
                it.details() == [forfeitedFirstNight: false] })
    }

    def "a shortening is recorded with the refund and a link to the manager's approval"() {
        given:
        stubShortenable(Reservation.ReservationStatus.CONFIRMED, true, openFolio(315.00))
        clock.today = LocalDate.of(2026, 7, 1)
        managerApprovalService.approve(*_) >> APPROVAL
        onReprice = { Reservation r -> folioTotalling(210.00) }
        managerApprovalService.record(*_) >> new ManagerApprovalRecord(4, "SHORTEN_STAY", 1, 9, FRONT_DESK, UUID.randomUUID(), 105.00,
                null, LocalDateTime.now())

        when:
        reservationLifecycle.shortenStay(1, LocalDate.of(2026, 7, 12), FRONT_DESK, "manager1", "1234")

        then:
        1 * auditService.record({ it.action() == AuditAction.SHORTENED && it.amount() == 105.00 && it.managerApprovalId() == 4 })
    }
}
