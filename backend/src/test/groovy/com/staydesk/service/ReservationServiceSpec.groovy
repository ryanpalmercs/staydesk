package com.staydesk.service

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
import com.staydesk.model.request.BacklogCheckInRequest
import com.staydesk.model.request.CreateMultiRoomReservationRequest
import com.staydesk.provider.ProviderFactory
import com.staydesk.repository.*
import com.staydesk.security.PiiCipher
import com.staydesk.reservation.StayCharges
import com.staydesk.reservation.pricing.CurrentRulesStayPricing
import com.staydesk.reservation.pricing.StayPricing
import com.staydesk.reservation.pricing.StayRequest
import com.staydesk.exception.CannotCancelException
import com.staydesk.model.PropertySetting
import com.staydesk.exception.ManagerApprovalDeniedException
import com.staydesk.payment.PaymentSource
import com.staydesk.payment.PaymentSourceResolver
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Unroll

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.LocalDateTime
import java.util.UUID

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
    ReservationService reservationService = new ReservationService(reservationRepository, roomRepository, roomTypeRepository,
            roomTypeAvailabilityRepository, folioRepository, stayPricing, stayCharges, paymentService, folioService,
            guestRepository, smsService, emailService, lockPasscodeService, providerFactory, paymentSourceResolver, paymentCredentialService,
            piiCipher, reusablePaymentCredentialRepository, housekeepingService, propertySettingsService, managerApprovalService, clock)

    // Spock matches setup() stubs before a test's given: stubs, so these defaults read fields a
    // test can set instead of being fixed values.
    List<RateOverride> activeOverrides = []
    BigDecimal perNightExtras = BigDecimal.ZERO

    def setup() {
        rateOverrideRepository.findOverlapping(*_) >> { activeOverrides }
        stayCharges.perNightExtrasPerNight(_) >> { perNightExtras }
        // Repricing hands back the reservation's folio as the test stubbed it.
        stayCharges.reprice(_) >> { Reservation r -> onReprice(r) }
        stayCharges.repriceIfActive(_) >> { Reservation r -> Optional.ofNullable(folioOf(r)) }
    }

    Closure<Folio> onReprice = { Reservation r -> folioOf(r) }

    /**
     * Simulates StayCharges posting each repriced stay onto the given folio, using the real pricing
     * rules, so booking tests assert real totals. Repricing the same reservation again replaces its
     * share rather than adding to it.
     */
    private Closure<Folio> postingQuotesOnto(Folio folio) {
        Map<Integer, BigDecimal> shareByReservation = [:]
        int nextKey = -1
        return { Reservation r ->
            int key = r.id() != 0 ? r.id() : nextKey--
            shareByReservation[key] = stayPricing.quote(StayRequest.of(r)).total()
            BigDecimal total = folio.total() + (shareByReservation.values().sum() as BigDecimal)
            new Folio(folio.id(), folio.status(), total, folio.paidAt(), folio.createdAt(), LocalDateTime.now())
        }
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
        paymentService.isRoomPaymentSettled(9) >> true
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.markNoShow(1)

        then:
        1 * stayCharges.forfeitFirstNight(res) >> folio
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
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        folioRepository.findById(9) >> Optional.of(folio)
        paymentService.isRoomPaymentSettled(9) >> true
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def result = reservationService.markNoShow(1)

        then:
        1 * stayCharges.forfeitFirstNight(res) >> folio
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
        1 * stayCharges.removeStay(res) >> folio
        0 * stayCharges.forfeitFirstNight(_)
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
        def res = stay(LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 10).plusDays(nights), Reservation.ReservationStatus.CONFIRMED, rateType)
        def rate = new Rate(1, rateType.name(), 1, rateAmount, LocalDateTime.now(), LocalDateTime.now())
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(500), null, LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        rateRepository.findByRateTypeAndGuestCount(rateType, 1) >> Optional.of(rate)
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
        rateType               | nights | rateAmount              || expectedBase
        Rate.RateType.NIGHTLY  | 3      | BigDecimal.valueOf(80)  || BigDecimal.valueOf(80)
        Rate.RateType.WEEKLY_5 | 5      | BigDecimal.valueOf(350) || BigDecimal.valueOf(70.00)
        Rate.RateType.WEEKLY_7 | 7      | BigDecimal.valueOf(490) || BigDecimal.valueOf(70.00)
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
        paymentService.isRoomPaymentSettled(9) >> true
        clock.today = LocalDate.of(2026, 7, 1)   // well ahead of the 7/10 check-in

        when:
        def result = reservationService.cancelReservation(1)

        then:
        1 * stayCharges.removeStay(res) >> folio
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

    def "syncBacklogFolios reprices each CHECKED_IN reservation's open folio and reports it"() {
        given:
        def checkedIn = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN)
        def confirmed = new Reservation(2, 10, 7, null, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false,
                LocalDateTime.now(), LocalDateTime.now(), "654321", null)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        reservationRepository.findAll() >> [checkedIn, confirmed]

        when:
        def result = reservationService.syncBacklogFolios()

        then:
        1 * stayCharges.repriceIfActive(checkedIn) >> Optional.of(folio)
        0 * stayCharges.repriceIfActive(confirmed)
        0 * paymentService._
        result.syncedCount() == 1
        result.confirmationCodes() == ["123456"]
    }

    def "syncBacklogFolios doesn't report a reservation whose folio couldn't be repriced"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN)
        reservationRepository.findAll() >> [res]

        when:
        def result = reservationService.syncBacklogFolios()

        then:
        1 * stayCharges.repriceIfActive(res) >> Optional.empty()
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






    def "updateReservation takes only the stay's facts from the request and reprices with the tier derived from the nights"() {
        given: "a checked-in guest extended from 3 to 7 nights with a second guest added"
        def existing = reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def checkedInAt = LocalDateTime.of(2026, 7, 10, 15, 0)
        existing = new Reservation(1, 9, 7, 3, 2, existing.checkInDate(), existing.checkOutDate(), existing.status(), checkedInAt, null,
                existing.rateType(), 1, Reservation.Channel.PHONE, false, LocalDateTime.of(2026, 7, 1, 9, 0), LocalDateTime.now(), "123456", null)
        and: "the request also tries to change status, timestamps, channel, tier and creation time"
        def incoming = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 17),
                Reservation.ReservationStatus.CHECKED_OUT, null, LocalDateTime.now(), Rate.RateType.NIGHTLY, 2, Reservation.Channel.WALK_IN, false,
                LocalDateTime.now(), LocalDateTime.now(), "999999", "Late arrival")

        reservationRepository.findById(1) >> Optional.of(existing)
        reservationRepository.findOverlapping(3, incoming.checkOutDate(), incoming.checkInDate()) >> []
        reservationRepository.save(_) >> { Reservation r -> r }
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 2) >> Optional.of(new Rate(1, "WEEKLY_7", 2, BigDecimal.valueOf(385), LocalDateTime.now(), LocalDateTime.now()))
        guestRepository.findById(7) >> Optional.empty()
        // the stay before the edit, priced to compare totals
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(2, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))

        when:
        def saved = reservationService.updateReservation(1, incoming)

        then:
        1 * stayCharges.repriceIfActive({ it.guestCount() == 2 && it.rateType() == Rate.RateType.WEEKLY_7 }) >> Optional.empty()
        saved.checkOutDate() == LocalDate.of(2026, 7, 17)
        saved.guestCount() == 2
        saved.specialRequests() == "Late arrival"
        saved.rateType() == Rate.RateType.WEEKLY_7
        saved.status() == Reservation.ReservationStatus.CHECKED_IN
        saved.checkedInAt() == checkedInAt
        saved.checkedOutAt() == null
        saved.channel() == Reservation.Channel.PHONE
        saved.createdAt() == LocalDateTime.of(2026, 7, 1, 9, 0)
        saved.confirmationCode() == "123456"
    }

    def "updateReservation won't move a checked-in guest's check-in date"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN))
        def incoming = stay(LocalDate.of(2026, 7, 11), LocalDate.of(2026, 7, 13), Reservation.ReservationStatus.CHECKED_IN)

        when:
        reservationService.updateReservation(1, incoming)

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.save(_)
        0 * stayCharges._
    }

    def "updateReservation won't change a checked-in guest's room type"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN))
        def incoming = new Reservation(1, 9, 7, 3, 5, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CHECKED_IN, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null)

        when:
        reservationService.updateReservation(1, incoming)

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.save(_)
    }

    @Unroll
    def "updateReservation refuses to edit a #status reservation"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(status, Reservation.Channel.WALK_IN))

        when:
        reservationService.updateReservation(1, stay(LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 14), status))

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.save(_)
        0 * stayCharges._

        where:
        status << [Reservation.ReservationStatus.CHECKED_OUT, Reservation.ReservationStatus.CANCELLED, Reservation.ReservationStatus.NO_SHOW]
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
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 17), new PaymentSource.CardOnFile())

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
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        reservationService.extendStay(1, LocalDate.of(2026, 7, 20), new PaymentSource.CardOnFile())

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
        reservationService.extendStay(1, LocalDate.of(2026, 7, 13), new PaymentSource.CardOnFile())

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
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 16), new PaymentSource.CardOnFile())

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
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        reservationService.extendStay(1, LocalDate.of(2026, 7, 16), new PaymentSource.CardOnFile())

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
        reservationService.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        reservationService.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        reservationService.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.CardOnFile())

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
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.Terminal(6))

        then:
        1 * paymentService.chargeCardPresent({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(80)) == 0 }, "elavon_cpi", "dev-token-1", _, _)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 14)
        result.amountCharged().compareTo(BigDecimal.valueOf(80)) == 0
    }

    def "extendStayTerminal throws PosDeviceNotFoundException when the given device doesn't resolve"() {
        given:
        posDeviceRepository.findById(6) >> Optional.empty()

        when:
        reservationService.extendStay(1, LocalDate.of(2026, 7, 16), new PaymentSource.Terminal(6))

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
        def result = reservationService.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.Terminal(null))

        then:
        1 * paymentService.chargeCardPresent({ it.id() == 9 }, _, "elavon_cpi_manual", "no-device-record-only", _, _)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 14)
        0 * posDeviceRepository.findById(_)
    }

    def "extendStayTerminal throws CardPresentRecordOnlyDisabledException when no device is given and record-only is disabled"() {
        given:
        providerFactory.isCardPresentRecordOnly() >> false

        when:
        reservationService.extendStay(1, LocalDate.of(2026, 7, 16), new PaymentSource.Terminal(null))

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
        guestRepository.findById(7) >> Optional.empty()
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(315), null, LocalDateTime.now(), LocalDateTime.now()))
        lockPasscodeService.issuePasscode(_, room) >> new LockPasscodeService.PasscodeResult(LockPasscodeService.PasscodeResult.Outcome.NO_LOCK_ASSIGNED, null)

        paymentService.isRoomPaymentSettled(9) >> false

        when:
        reservationService.checkIn(1, 5, new PaymentSource.Card("cred-1"), new PaymentSource.Card("token-1"))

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

        paymentService.isRoomPaymentSettled(9) >> true

        when:
        reservationService.checkIn(1, 5, new PaymentSource.Card("cred-1"), new PaymentSource.Card("token-1"))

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

        paymentService.isRoomPaymentSettled(9) >> false

        when:
        reservationService.checkIn(1, 5, new PaymentSource.Terminal(6), new PaymentSource.Terminal(6))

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

        paymentService.isRoomPaymentSettled(9) >> true

        when:
        reservationService.checkIn(1, 5, new PaymentSource.Terminal(6), new PaymentSource.Terminal(6))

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

        paymentService.isRoomPaymentSettled(9) >> false

        when:
        reservationService.checkIn(1, 5, new PaymentSource.Card("cred-1"), new PaymentSource.Card("token-1"))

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

        paymentService.isRoomPaymentSettled(9) >> true

        when:
        reservationService.checkIn(1, 5, new PaymentSource.Terminal(6), new PaymentSource.Terminal(6))

        then:
        0 * folioService.postCharge(_, _, _)
        0 * paymentService.chargeFullStay(*_)
    }

    def "payFullStayNow charges the folio's real total, including any already-posted extras, for a WALK_IN reservation, without assigning a room or creating a hold"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(315), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        paymentService.isRoomPaymentSettled(9) >> false

        when:
        reservationService.payFullStayNow(1, new PaymentSource.Card("token-1"))

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(315)) == 0 }, _, "token-1", _)
        0 * reservationRepository.assignRoom(_, _)
        0 * lockPasscodeService.issuePasscode(_, _)
        0 * paymentService.createIncidentalHold(_, _, _, _)
    }

    def "payFullStayNow throws StayAlreadySettledException when the room is already paid"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        paymentService.isRoomPaymentSettled(9) >> true

        when:
        reservationService.payFullStayNow(1, new PaymentSource.Card("token-1"))

        then:
        thrown(StayAlreadySettledException)
        0 * stayCharges.reprice(_)
        0 * paymentService.chargeFullStay(*_)
    }

    def "payFullStayNow throws InvalidReservationException for a non-WALK_IN reservation"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        reservationRepository.findById(1) >> Optional.of(res)

        when:
        reservationService.payFullStayNow(1, new PaymentSource.Card("token-1"))

        then:
        thrown(InvalidReservationException)
        0 * paymentService.chargeFullStay(*_)
    }

    def "payFullStayNowTerminal charges the folio's real total, including any already-posted extras, for a WALK_IN reservation, without assigning a room or creating a hold"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(315), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())

        posDeviceRepository.findById(6) >> Optional.of(device)
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        paymentService.isRoomPaymentSettled(9) >> false

        when:
        reservationService.payFullStayNow(1, new PaymentSource.Terminal(6))

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(315)) == 0 }, _, "dev-token-1", _)
        0 * reservationRepository.assignRoom(_, _)
        0 * lockPasscodeService.issuePasscode(_, _)
        0 * paymentService.createIncidentalHold(_, _, _, _)
    }

    def "payFullStayNowTerminal throws StayAlreadySettledException when the room is already paid"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())

        posDeviceRepository.findById(6) >> Optional.of(device)
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        paymentService.isRoomPaymentSettled(9) >> true

        when:
        reservationService.payFullStayNow(1, new PaymentSource.Terminal(6))

        then:
        thrown(StayAlreadySettledException)
        0 * stayCharges.reprice(_)
        0 * paymentService.chargeFullStay(*_)
    }

    def "estimateCheckInCharge reports the folio's whole-stay total as due when the room isn't paid yet"() {
        given: "the whole stay (240) plus an extra (75) is already on the folio"
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(315), null, LocalDateTime.now(), LocalDateTime.now())
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        paymentService.isRoomPaymentSettled(9) >> false

        when:
        def result = reservationService.estimateCheckInCharge(1)

        then:
        result.total().compareTo(BigDecimal.valueOf(315)) == 0
        result.roomChargeDue()
    }

    def "estimateCheckInCharge reports no room charge due once the room is paid"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        paymentService.isRoomPaymentSettled(9) >> true

        when:
        def result = reservationService.estimateCheckInCharge(1)

        then:
        result.total().compareTo(BigDecimal.valueOf(240)) == 0
        !result.roomChargeDue()
    }

    def "estimateCheckInCharge reports the room as due for a PHONE reservation that deferred payment to check-in"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        paymentService.isRoomPaymentSettled(9) >> false

        when:
        def result = reservationService.estimateCheckInCharge(1)

        then:
        result.total().compareTo(BigDecimal.valueOf(240)) == 0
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
        onReprice = postingQuotesOnto(savedFolio)

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.of(legacyPricedGuest())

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
        onReprice = postingQuotesOnto(savedFolio)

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
        // the legacy weekly 322.70 split across 7 nights totals exactly 322.70, not 7 x 322.70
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
        onReprice = postingQuotesOnto(savedFolio)

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()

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
        onReprice = postingQuotesOnto(savedFolio)

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()
        folioService.addExtra(_, _, _) >>
                { Integer folioId, Integer extraId, Integer quantity -> new Folio(folioId, Folio.FolioStatus.OPEN, BigDecimal.valueOf(185), null, LocalDateTime.now(), LocalDateTime.now()) }

        when:
        reservationService.createReservation(draft, "token-1", [new FolioService.ExtraSelection(2, 1)])

        then:
        1 * folioService.addExtra(9, 2, 1) >>
                new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(185), null, LocalDateTime.now(), LocalDateTime.now())
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(185)) == 0 }, _, "token-1", _, _)
    }

    def "createReservation posts the whole stay at booking but doesn't charge a PHONE booking that deferred payment to check-in"() {
        given:
        def draft = new Reservation(0, 0, 7, null, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE,
                false, LocalDateTime.now(), LocalDateTime.now(), null, null)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()

        when:
        reservationService.createReservation(draft, null, [])

        then:
        1 * stayCharges.reprice({ it.checkInDate() == LocalDate.of(2026, 8, 1) && it.checkOutDate() == LocalDate.of(2026, 8, 3) }) >> savedFolio
        0 * paymentService.chargeFullStay(*_)
    }

    def "createReservation derives the tier from the stay length and ignores the requested rate type and status"() {
        given: "a 3-night stay (the NIGHTLY tier) sent as WEEKLY_5 and CHECKED_IN"
        def draft = new Reservation(0, 0, 7, null, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 4),
                Reservation.ReservationStatus.CHECKED_IN, LocalDateTime.now(), null, Rate.RateType.WEEKLY_5, 1, Reservation.Channel.PHONE,
                false, LocalDateTime.now(), LocalDateTime.now(), null, null)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        onReprice = postingQuotesOnto(savedFolio)

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        reservationRepository.existsByConfirmationCode(_) >> false
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()

        when:
        def saved = reservationService.createReservation(draft, "token-1", [])

        then:
        1 * reservationRepository.save({ it.rateType() == Rate.RateType.NIGHTLY && it.status() == Reservation.ReservationStatus.CONFIRMED && it.checkedInAt() == null }) >> { Reservation r -> r }
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(240)) == 0 }, _, "token-1", null, _)
        saved.rateType() == Rate.RateType.NIGHTLY
    }

    def "createReservation accepts a 6-night stay at the WEEKLY_5 tier, priced per night"() {
        given:
        def draft = new Reservation(0, 0, 7, null, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 7),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.WEEKLY_5, 1, Reservation.Channel.PHONE,
                false, LocalDateTime.now(), LocalDateTime.now(), null, null)
        def roomType = new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now())
        def rate = new Rate(1, "WEEKLY_5", 1, BigDecimal.valueOf(325), LocalDateTime.now(), LocalDateTime.now())
        def savedFolio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
        onReprice = postingQuotesOnto(savedFolio)

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_5, 1) >> Optional.of(rate)
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()

        when:
        reservationService.createReservation(draft, "token-1", [])

        then:
        // 6 nights at 325 / 5 = 65.00 per night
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
        onReprice = postingQuotesOnto(savedFolio)

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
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
        // 3 nights x 2 rooms, each posted to the shared folio
        2 * stayCharges.reprice({ it.folioId() == 9 }) >> { Reservation r -> onReprice(r) }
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
        onReprice = postingQuotesOnto(savedFolio)

        roomTypeRepository.findById(2) >> Optional.of(queen)
        roomTypeRepository.findById(3) >> Optional.of(double_)
        roomTypeAvailabilityRepository.isAvailableForRange(_, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.empty()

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
        onReprice = postingQuotesOnto(savedFolio)
        // smsConsent is true here specifically to prove the skip is driven by the WALK_IN channel filter, not by consent
        def guest = new Guest(7, new EncryptedString("James"), new EncryptedString("Reece"), new EncryptedString("james@example.com"),
                "hash", new EncryptedString("5551234567"), "hash", true, false, null, null, null, false,
                false, null, Rate.RateType.NIGHTLY, false, Guest.GuestType.INDIVIDUAL, "", LocalDateTime.now(), LocalDateTime.now())

        roomTypeRepository.findById(2) >> Optional.of(roomType)
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, _) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        reservationRepository.existsByConfirmationCode(_) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        folioRepository.save(_) >> savedFolio
        guestRepository.findById(7) >> Optional.of(guest)

        when:
        reservationService.createMultiRoomReservation(7, rooms, checkInDate, checkOutDate,
                Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, null)

        then:
        1 * stayCharges.reprice({ it.folioId() == 9 }) >> { Reservation r -> onReprice(r) }
        0 * paymentService.chargeFullStay(*_)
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

        when:
        def result = reservationService.settleWalkInStay(9, new PaymentSource.Card("token-1"))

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

        when:
        def result = reservationService.settleWalkInStay(9, new PaymentSource.Terminal(6))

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

        when:
        reservationService.settleWalkInStay(9, new PaymentSource.Card("token-1"))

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
        activeOverrides = [override]

        when:
        reservationService.settleWalkInStay(9, new PaymentSource.Card("token-1"))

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
        activeOverrides = [override]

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

        activeOverrides = [new RateOverride(3, "NIGHTLY", 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                BigDecimal.valueOf(200), "Surge", LocalDateTime.now(), LocalDateTime.now())]

        when:
        def result = reservationService.estimateTotal(Rate.RateType.NIGHTLY, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3), 7)

        then:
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
        activeOverrides = [override]

        when:
        def result = reservationService.estimateTotal(Rate.RateType.NIGHTLY, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3), 7)

        then:
        result.subtotal().compareTo(BigDecimal.valueOf(160)) == 0
    }

    def "estimateTotal tiers an active WEEKLY_7 rate override's flat total the same way the base rate is tiered"() {
        // The override's amount is a flat total for the WEEKLY_7 tier, same as rates.amount - it
        // must be split across nights via the tier, not charged in full on every night it
        // covers (that would price a weekly override as if it were a NIGHTLY one).
        given:
        def rate = new Rate(1, "WEEKLY_7", 1, BigDecimal.valueOf(362.70), LocalDateTime.now(), LocalDateTime.now())
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.WEEKLY_7, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }

        // end_date is exclusive: Aug 1 -> Aug 2 covers exactly the first (Aug 1) night of the tier
        def override = new RateOverride(3, "WEEKLY_7", 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 2),
                BigDecimal.valueOf(420.00), "Holiday surge", LocalDateTime.now(), LocalDateTime.now())
        activeOverrides = [override]

        when:
        // Aug 1 -> Aug 8: exactly 7 nights, the 1st (Aug 1) covered by the override
        def result = reservationService.estimateTotal(Rate.RateType.WEEKLY_7, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 8), null)

        then:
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
        paymentService.isRoomPaymentSettled(9) >> paid
        reservationRepository.existsOtherActiveByFolioId(9, 1) >> false
        reservationRepository.save(_) >> { Reservation r -> r }
        res
    }

    def "cancelling a paid stay at least the window ahead of check-in takes the nights off and refunds the share in full"() {
        given: "check-in is 7/10; today is 7/08, exactly 2 days out"
        def folio = openFolio()
        def res = stubCancellable(true, folio)
        clock.today = LocalDate.of(2026, 7, 8)

        when:
        def result = reservationService.cancelReservation(1)

        then:
        1 * stayCharges.removeStay(res) >> folio
        0 * stayCharges.forfeitFirstNight(_)
        1 * paymentService.refundReservationShare(folio, { it.compareTo(BigDecimal.valueOf(240)) == 0 }, BigDecimal.ZERO)
        1 * paymentService.releaseHolds(folio)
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
        reservationService.cancelReservation(1)

        then:
        1 * stayCharges.forfeitFirstNight(res) >> folio
        0 * stayCharges.removeStay(_)
        1 * paymentService.refundReservationShare(folio, { it.compareTo(BigDecimal.valueOf(240)) == 0 }, { it.compareTo(BigDecimal.valueOf(80)) == 0 })
        1 * paymentService.releaseHolds(folio)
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
        reservationService.cancelReservation(1)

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
        reservationService.cancelReservation(1)

        then:
        1 * stayCharges.removeStay(res) >> folio
        0 * stayCharges.forfeitFirstNight(_)
        0 * paymentService.refundReservationShare(*_)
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
        reservationService.cancelReservation(1)

        then:
        thrown(CannotCancelException)
        0 * stayCharges._
        0 * reservationRepository.save(_)

        where:
        status << [Reservation.ReservationStatus.CHECKED_IN, Reservation.ReservationStatus.CHECKED_OUT,
                   Reservation.ReservationStatus.CANCELLED, Reservation.ReservationStatus.NO_SHOW]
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

    def "checking out before the checkout date keeps the unused nights as non-refundable and records the actual departure"() {
        given: "a 7/10 - 7/13 stay checking out on 7/11"
        def folio = openFolio()
        def res = stubCheckedOutable(folio)
        clock.today = LocalDate.of(2026, 7, 11)

        when:
        reservationService.checkOut(1)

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
        reservationService.checkOut(1)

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
        reservationService.checkOut(1)

        then:
        1 * paymentService.closeRecordOnlyHolds({ it.id() == 9 && it.status() == Folio.FolioStatus.CLOSED })
    }

    def "updateReservation won't shorten a checked-in stay; leaving early goes through checkout"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN))
        def incoming = stay(LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 12), Reservation.ReservationStatus.CHECKED_IN)

        when:
        reservationService.updateReservation(1, incoming)

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.save(_)
        0 * stayCharges._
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
        paymentService.isRoomPaymentSettled(9) >> paid
        reservationRepository.save(_) >> { Reservation r -> r }
        res
    }

    def "shortenStay with a manager's approval reprices to the new dates, refunds the removed nights and extras, and records who asked and who approved"() {
        given: "a paid 7/10 - 7/13 booking (3 x 80) with a 25/night pet fee, shortened to 7/12"
        def folio = openFolio()
        stubShortenable(Reservation.ReservationStatus.CONFIRMED, true, folio)
        perNightExtras = BigDecimal.valueOf(25)
        clock.today = LocalDate.of(2026, 7, 1)

        when:
        def result = reservationService.shortenStay(1, LocalDate.of(2026, 7, 12), FRONT_DESK, "manager1", "1234")

        then:
        1 * managerApprovalService.approve(FRONT_DESK, "manager1", "1234") >> APPROVAL
        1 * stayCharges.reprice({ it.checkOutDate() == LocalDate.of(2026, 7, 12) }) >> folio
        1 * paymentService.refundReservationShare(folio, { it.compareTo(BigDecimal.valueOf(105)) == 0 }, BigDecimal.ZERO)
        1 * managerApprovalService.record(APPROVAL, FRONT_DESK, "SHORTEN_STAY", 1, 9, { it.compareTo(BigDecimal.valueOf(105)) == 0 }, _)
        result.reservation().checkOutDate() == LocalDate.of(2026, 7, 12)
        result.amountRefunded().compareTo(BigDecimal.valueOf(105)) == 0
    }

    def "shortenStay on an unpaid booking reprices and records the approval but refunds nothing"() {
        given:
        def folio = openFolio()
        stubShortenable(Reservation.ReservationStatus.CONFIRMED, false, folio)
        clock.today = LocalDate.of(2026, 7, 1)

        when:
        def result = reservationService.shortenStay(1, LocalDate.of(2026, 7, 12), FRONT_DESK, "manager1", "1234")

        then:
        1 * managerApprovalService.approve(FRONT_DESK, _, _) >> APPROVAL
        0 * paymentService.refundReservationShare(*_)
        1 * managerApprovalService.record(APPROVAL, FRONT_DESK, "SHORTEN_STAY", 1, 9, BigDecimal.ZERO, _)
        result.amountRefunded() == BigDecimal.ZERO
    }

    def "shortenStay changes nothing when the manager approval is denied"() {
        given:
        stubShortenable(Reservation.ReservationStatus.CHECKED_IN, true, openFolio())
        clock.today = LocalDate.of(2026, 7, 11)

        when:
        reservationService.shortenStay(1, LocalDate.of(2026, 7, 12), FRONT_DESK, "frontdesk", "0000")

        then:
        1 * managerApprovalService.approve(FRONT_DESK, "frontdesk", "0000") >> { throw new ManagerApprovalDeniedException() }
        thrown(ManagerApprovalDeniedException)
        0 * stayCharges._
        0 * reservationRepository.save(_)
        0 * paymentService.refundReservationShare(*_)
        0 * managerApprovalService.record(*_)
    }

    @Unroll
    def "shortenStay refuses a checkout of #newCheckOut (stay 7/10 - 7/13, today 7/12, checked in) before asking for approval"() {
        given:
        stubShortenable(Reservation.ReservationStatus.CHECKED_IN, true, openFolio())
        clock.today = LocalDate.of(2026, 7, 12)

        when:
        reservationService.shortenStay(1, newCheckOut, FRONT_DESK, "manager1", "1234")

        then:
        thrown(InvalidReservationException)
        0 * managerApprovalService._

        where:
        newCheckOut << [LocalDate.of(2026, 7, 13), LocalDate.of(2026, 7, 14), LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 11)]
    }

    def "updateReservation won't shorten a paid booking; that needs a manager"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE))
        paymentService.isRoomPaymentSettled(9) >> true

        when:
        reservationService.updateReservation(1, stay(LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 12), Reservation.ReservationStatus.CONFIRMED))

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.save(_)
    }

    def "updateReservation still shortens an unpaid booking freely"() {
        given:
        reservationRepository.findById(1) >> Optional.of(new Reservation(1, 9, 7, null, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null))
        paymentService.isRoomPaymentSettled(9) >> false
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        guestRepository.findById(7) >> Optional.empty()
        reservationRepository.save(_) >> { Reservation r -> r }
        def incoming = new Reservation(1, 9, 7, null, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 12),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null)

        when:
        def saved = reservationService.updateReservation(1, incoming)

        then:
        saved.checkOutDate() == LocalDate.of(2026, 7, 12)
        1 * stayCharges.repriceIfActive(_) >> Optional.empty()
    }

    def "updateReservation lets a paid booking shift its dates without losing nights"() {
        given:
        reservationRepository.findById(1) >> Optional.of(new Reservation(1, 9, 7, null, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null))
        paymentService.isRoomPaymentSettled(9) >> true
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        guestRepository.findById(7) >> Optional.empty()
        reservationRepository.save(_) >> { Reservation r -> r }
        def shifted = new Reservation(1, 9, 7, null, 2, LocalDate.of(2026, 7, 12), LocalDate.of(2026, 7, 15),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null)

        when:
        def saved = reservationService.updateReservation(1, shifted)

        then:
        saved.checkInDate() == LocalDate.of(2026, 7, 12)
        saved.checkOutDate() == LocalDate.of(2026, 7, 15)
    }

    // ---------- edits that lower a paid stay's total ----------

    private Reservation stubEditable(int guestCount, boolean paid, Folio folio) {
        def existing = new Reservation(1, 9, 7, null, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, guestCount, Reservation.Channel.PHONE, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null)
        reservationRepository.findById(1) >> Optional.of(existing)
        folioRepository.findById(9) >> Optional.of(folio)
        paymentService.isRoomPaymentSettled(9) >> paid
        roomTypeRepository.findById(2) >> Optional.of(new RoomType(2, "QUEEN", 5, 0, false, LocalDateTime.now(), LocalDateTime.now()))
        roomTypeAvailabilityRepository.isAvailableForRange(2, _, _, 1) >> true
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 2) >> Optional.of(new Rate(2, "NIGHTLY", 2, BigDecimal.valueOf(100), LocalDateTime.now(), LocalDateTime.now()))
        guestRepository.findById(7) >> Optional.empty()
        existing
    }

    private static Reservation withGuests(Reservation r, int guestCount) {
        new Reservation(r.id(), r.folioId(), r.guestId(), r.roomId(), r.roomTypeId(), r.checkInDate(), r.checkOutDate(), r.status(),
                r.checkedInAt(), r.checkedOutAt(), r.rateType(), guestCount, r.channel(), r.legalHold(), r.createdAt(), r.updatedAt(),
                r.confirmationCode(), r.specialRequests())
    }

    def "lowering a paid stay's total needs a manager, refunds the difference, and records the approval"() {
        given: "a paid 3-night stay for 2 guests (3 x 100) edited down to 1 guest (3 x 80)"
        def folio = openFolio(BigDecimal.valueOf(300))
        def existing = stubEditable(2, true, folio)

        when:
        def saved = reservationService.updateReservation(1, withGuests(existing, 1), FRONT_DESK, "manager1", "1234")

        then:
        1 * managerApprovalService.approve(FRONT_DESK, "manager1", "1234") >> APPROVAL
        1 * reservationRepository.save({ it.guestCount() == 1 }) >> { Reservation r -> r }
        1 * paymentService.refundReservationShare(folio, { it.compareTo(BigDecimal.valueOf(60)) == 0 }, BigDecimal.ZERO)
        1 * managerApprovalService.record(APPROVAL, FRONT_DESK, "LOWER_STAY_TOTAL", 1, 9, { it.compareTo(BigDecimal.valueOf(60)) == 0 }, "guests 2 -> 1")
        saved.guestCount() == 1
    }

    def "a price-lowering edit to a paid stay changes nothing without a valid approval"() {
        given:
        def folio = openFolio(BigDecimal.valueOf(300))
        def existing = stubEditable(2, true, folio)

        when:
        reservationService.updateReservation(1, withGuests(existing, 1), FRONT_DESK, null, null)

        then:
        1 * managerApprovalService.approve(FRONT_DESK, null, null) >> { throw new ManagerApprovalDeniedException() }
        thrown(ManagerApprovalDeniedException)
        0 * reservationRepository.save(_)
        0 * stayCharges._
        0 * paymentService.refundReservationShare(*_)
    }

    def "lowering an unpaid stay's total needs no approval"() {
        given:
        def existing = stubEditable(2, false, openFolio(BigDecimal.valueOf(300)))
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        reservationService.updateReservation(1, withGuests(existing, 1))

        then:
        0 * managerApprovalService._
        0 * paymentService.refundReservationShare(*_)
        1 * stayCharges.repriceIfActive({ it.guestCount() == 1 }) >> Optional.empty()
    }

    def "raising a paid stay's total needs no approval"() {
        given:
        def existing = stubEditable(1, true, openFolio(BigDecimal.valueOf(240)))
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        def saved = reservationService.updateReservation(1, withGuests(existing, 2))

        then:
        0 * managerApprovalService._
        0 * paymentService.refundReservationShare(*_)
        saved.guestCount() == 2
    }

    // ---------- payment sources ----------

    def "extendStay doesn't take a newly entered online card"() {
        when:
        reservationService.extendStay(1, LocalDate.of(2026, 7, 14), new PaymentSource.Card("tok-1"))

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository._
        0 * stayCharges._
        0 * paymentService._
    }

    def "checkIn without a room payment is refused up front when the room isn't paid yet"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.ONLINE))
        paymentService.isRoomPaymentSettled(9) >> false

        when:
        reservationService.checkIn(1, 3, new PaymentSource.Card("incidentals-tok"), null)

        then:
        thrown(InvalidReservationException)
        0 * reservationRepository.assignRoom(*_)
        0 * reservationRepository.updateReservationStatusToCheckedIn(*_)
        0 * stayCharges._
        0 * paymentService.createIncidentalHold(*_)
    }
}
