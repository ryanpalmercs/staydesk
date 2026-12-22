package com.staydesk.service

import com.staydesk.model.request.PaperStayRequest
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
import com.staydesk.exception.ApprovalRequiredException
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
            guestRepository, smsService, emailService, providerFactory, paymentSourceResolver, piiCipher, managerApprovalService, clock)

    // Spock matches setup() stubs before a test's given: stubs, so these defaults read fields a
    // test can set instead of being fixed values.
    List<RateOverride> activeOverrides = []
    BigDecimal perNightExtras = BigDecimal.ZERO

    // What the guest has paid toward folio 9. The balance calls are derived from it, as the real
    // PaymentService does, so they always agree (PaymentServiceSpec covers the real arithmetic).
    BigDecimal paid = BigDecimal.ZERO

    // When set, an edit's repricing posts the stay at its new price (the real pricing rules, plus
    // per-night extras) instead of handing back the folio unchanged.
    boolean repriceToNewPrice = false

    def setup() {
        rateOverrideRepository.findOverlapping(*_) >> { activeOverrides }
        stayCharges.perNightExtrasPerNight(_) >> { perNightExtras }
        // Repricing hands back the reservation's folio as the test stubbed it.
        stayCharges.reprice(_) >> { Reservation r -> onReprice(r) }
        stayCharges.repriceIfActive(_) >> { Reservation r -> Optional.ofNullable(repriceToNewPrice ? pricedFolio(r) : folioOf(r)) }
        paymentService.amountPaid(_) >> { paid }
        paymentService.hasPaid(_) >> { paid.signum() > 0 }
        paymentService.balanceDue(_) >> { Folio f -> (f.total() - paid).max(BigDecimal.ZERO) }
        paymentService.overpayment(_) >> { Folio f -> (paid - f.total()).max(BigDecimal.ZERO) }
    }

    /** Folio 9 with this stay posted at its current price. */
    private Folio pricedFolio(Reservation r) {
        long nights = java.time.temporal.ChronoUnit.DAYS.between(r.checkInDate(), r.checkOutDate())
        BigDecimal total = stayPricing.quote(StayRequest.of(r)).total() + perNightExtras * nights
        new Folio(9, Folio.FolioStatus.OPEN, total, null, LocalDateTime.now(), LocalDateTime.now())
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

    private static BacklogCheckInRequest backlogRequest(String email = null, String phoneNumber = null) {
        new BacklogCheckInRequest(5, "James", "Reece", email, phoneNumber,
                LocalDate.of(2026, 8, 21), LocalDate.of(2026, 8, 28), null, null)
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

    // ---------- manager-approved shortening ----------

    private static final UUID FRONT_DESK = UUID.fromString("00000000-0000-0000-0000-0000000000fd")

    private static final ManagerApprovalService.ManagerApproval APPROVAL =
            new ManagerApprovalService.ManagerApproval(UUID.fromString("00000000-0000-0000-0000-0000000000aa"), "manager1")

    // ---------- edits that lower a paid stay's total ----------

    private Reservation stubEditable(int guestCount, boolean paid, Folio folio) {
        def existing = new Reservation(1, 9, 7, null, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, guestCount, Reservation.Channel.PHONE, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null)
        reservationRepository.findById(1) >> Optional.of(existing)
        folioRepository.findById(9) >> Optional.of(folio)
        this.paid = paid ? folio.total() : BigDecimal.ZERO
        repriceToNewPrice = true
        reservationRepository.save(_) >> { Reservation r -> r }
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
        def e = thrown(InvalidReservationException)
        e.message == "A checked-in guest's check-in date can't change."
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

    def "payFullStayNow charges the folio's real total, including any already-posted extras, for a WALK_IN reservation, without assigning a room or creating a hold"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.WALK_IN, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(315), null, LocalDateTime.now(), LocalDateTime.now())
        folioRepository.findById(9) >> Optional.of(folio)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()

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
        folioRepository.findById(9) >> Optional.of(folio)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())

        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        paid = folio.total()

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
        folioRepository.findById(9) >> Optional.of(folio)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())

        posDeviceRepository.findById(6) >> Optional.of(device)
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()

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
        folioRepository.findById(9) >> Optional.of(folio)
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now())
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())

        posDeviceRepository.findById(6) >> Optional.of(device)
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        guestRepository.findById(7) >> Optional.empty()
        paid = folio.total()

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
        paid = folio.total()

        when:
        def result = reservationService.estimateCheckInCharge(1)

        then:
        result.total().compareTo(BigDecimal.ZERO) == 0   // nothing left for check-in to charge
        !result.roomChargeDue()
    }

    def "estimateCheckInCharge reports the room as due for a PHONE reservation that deferred payment to check-in"() {
        given:
        def res = reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE, Rate.RateType.NIGHTLY)
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(240), null, LocalDateTime.now(), LocalDateTime.now())
        reservationRepository.findById(1) >> Optional.of(res)
        folioRepository.getFolioByReservationId(1) >> Optional.of(folio)

        when:
        def result = reservationService.estimateCheckInCharge(1)

        then:
        result.total().compareTo(BigDecimal.valueOf(240)) == 0
        result.roomChargeDue()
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
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(480), null, now, now)   // both stays' nights
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), now, now)

        folioRepository.findById(9) >> Optional.of(folio)
        reservationRepository.findByFolioId(9) >> [res1, res2]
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
        def folio = new Folio(9, Folio.FolioStatus.OPEN, BigDecimal.valueOf(480), null, now, now)   // both stays' nights
        def rate = new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), now, now)
        def device = new PosDevice(6, "dev-token-1", "Front Desk", null, now, now, now)

        posDeviceRepository.findById(6) >> Optional.of(device)
        folioRepository.findById(9) >> Optional.of(folio)
        reservationRepository.findByFolioId(9) >> [res1, res2]
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(rate)
        folioService.estimateWithTax(_) >> { BigDecimal base -> base }
        guestRepository.findById(7) >> Optional.empty()

        when:
        def result = reservationService.settleWalkInStay(9, new PaymentSource.Terminal(6))

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, { BigDecimal amt -> amt.compareTo(BigDecimal.valueOf(480)) == 0 }, _, "dev-token-1", null)
        result.id() == 9
    }

    // How a stay is priced (tiers, cumulative rounding, regular guests, overrides) is covered in
    // CurrentRulesStayPricingSpec. Settling charges what's on the folio, whatever priced it.

    def "settleWalkInStay charges what's on the folio, such as a paper-stay price, not a fresh price"() {
        given: "the rules would price this 2-night stay at 160, but the folio carries the 150 the guest was charged"
        def now = LocalDateTime.now()
        def res = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false, now, now, "123456", null)
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, 150.00, null, now, now))
        reservationRepository.findByFolioId(9) >> [res]
        guestRepository.findById(7) >> Optional.empty()

        when:
        reservationService.settleWalkInStay(9, new PaymentSource.Card("token-1"))

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, 150.00, _, "token-1", null)
    }

    def "settleWalkInStay charges only what's still owed after a partial payment"() {
        given:
        def now = LocalDateTime.now()
        def res = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 4),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false, now, now, "123456", null)
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, 240.00, null, now, now))
        reservationRepository.findByFolioId(9) >> [res]
        guestRepository.findById(7) >> Optional.empty()
        paid = 100.00

        when:
        reservationService.settleWalkInStay(9, new PaymentSource.Card("token-1"))

        then:
        1 * paymentService.chargeFullStay({ it.id() == 9 }, 140.00, _, "token-1", null)
    }

    def "settleWalkInStay refuses a stay with nothing left to pay"() {
        given:
        def now = LocalDateTime.now()
        def res = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false, now, now, "123456", null)
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, 160.00, null, now, now))
        reservationRepository.findByFolioId(9) >> [res]
        paid = 160.00

        when:
        reservationService.settleWalkInStay(9, new PaymentSource.Card("token-1"))

        then:
        thrown(StayAlreadySettledException)
        0 * paymentService.chargeFullStay(*_)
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

    def "updateReservation asks for a manager before shortening a checked-in stay"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN))
        clock.today = LocalDate.of(2026, 7, 11)
        def incoming = stay(LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 12), Reservation.ReservationStatus.CHECKED_IN)

        when:
        reservationService.updateReservation(1, incoming)

        then:
        def e = thrown(ApprovalRequiredException)
        e.message.contains("manager")
        0 * reservationRepository.save(_)
        0 * stayCharges._
    }

    def "updateReservation asks for a manager before shortening a paid booking"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CONFIRMED, Reservation.Channel.PHONE))
        paid = 240.00

        when:
        reservationService.updateReservation(1, stay(LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 12), Reservation.ReservationStatus.CONFIRMED))

        then:
        thrown(ApprovalRequiredException)
        0 * reservationRepository.save(_)
    }

    def "updateReservation still shortens an unpaid booking freely"() {
        given:
        reservationRepository.findById(1) >> Optional.of(new Reservation(1, 9, 7, null, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CONFIRMED, null, null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.PHONE, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null))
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
        paid = 240.00
        folioRepository.findById(9) >> Optional.of(new Folio(9, Folio.FolioStatus.OPEN, 240.00, null, LocalDateTime.now(), LocalDateTime.now()))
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

    def "lowering a paid stay's total needs a manager, refunds the difference, and records the approval"() {
        given: "a paid 3-night stay for 2 guests (3 x 100) edited down to 1 guest (3 x 80)"
        def folio = openFolio(BigDecimal.valueOf(300))
        def existing = stubEditable(2, true, folio)

        when:
        def saved = reservationService.updateReservation(1, withGuests(existing, 1), FRONT_DESK, "manager1", "1234")

        then:
        1 * managerApprovalService.approve(FRONT_DESK, "manager1", "1234") >> APPROVAL
        1 * reservationRepository.save({ it.guestCount() == 1 }) >> { Reservation r -> r }
        1 * paymentService.refund({ it.id() == 9 && it.total() == 240.00 }, { it.compareTo(BigDecimal.valueOf(60)) == 0 })
        1 * managerApprovalService.record(APPROVAL, FRONT_DESK, "LOWER_STAY_TOTAL", 1, 9, { it.compareTo(BigDecimal.valueOf(60)) == 0 }, "guests 2 -> 1")
        saved.guestCount() == 1
    }

    def "a price-lowering edit to a paid stay asks for a manager when no approval was given"() {
        given:
        def folio = openFolio(BigDecimal.valueOf(300))
        def existing = stubEditable(2, true, folio)

        when:
        reservationService.updateReservation(1, withGuests(existing, 1), FRONT_DESK, null, null)

        then:
        def e = thrown(ApprovalRequiredException)
        e.message.contains("lowers what the guest paid")
        0 * managerApprovalService._
        // The edit was saved before asking; refusing throws and the transaction undoes it.
        0 * paymentService.refund(*_)
    }

    def "a price-lowering edit to a paid stay changes nothing when the manager approval is refused"() {
        given:
        def folio = openFolio(BigDecimal.valueOf(300))
        def existing = stubEditable(2, true, folio)

        when:
        reservationService.updateReservation(1, withGuests(existing, 1), FRONT_DESK, "manager1", "9999")

        then:
        1 * managerApprovalService.approve(FRONT_DESK, "manager1", "9999") >> { throw new ManagerApprovalDeniedException() }
        thrown(ManagerApprovalDeniedException)
        // The edit was saved before asking; refusing throws and the transaction undoes it.
        0 * managerApprovalService.record(*_)
        0 * paymentService.refund(*_)
    }

    def "lowering an unpaid stay's total needs no approval"() {
        given:
        def existing = stubEditable(2, false, openFolio(BigDecimal.valueOf(300)))
        reservationRepository.save(_) >> { Reservation r -> r }

        when:
        reservationService.updateReservation(1, withGuests(existing, 1))

        then:
        0 * managerApprovalService._
        0 * paymentService.refund(*_)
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
        0 * paymentService.refund(*_)
        saved.guestCount() == 2
    }

    // ---------- shortening on the Edit screen, with a manager's approval ----------

    private static Reservation edited(Reservation r, int guestCount, LocalDate checkOutDate) {
        new Reservation(r.id(), r.folioId(), r.guestId(), r.roomId(), r.roomTypeId(), r.checkInDate(), checkOutDate, r.status(),
                r.checkedInAt(), r.checkedOutAt(), r.rateType(), guestCount, r.channel(), r.legalHold(), r.createdAt(), r.updatedAt(),
                r.confirmationCode(), r.specialRequests())
    }

    def "shortening a paid stay and changing its guest count is one approved save: save, approve, record, then refund the combined difference"() {
        given: "a fully paid 7/10 - 7/13 stay for 2 (3 x 100, plus a 25/night pet fee: 375), edited to 1 guest checking out 7/12 (2 x 80 + 2 x 25: 210)"
        def folio = openFolio(BigDecimal.valueOf(375))
        def existing = stubEditable(2, true, folio)
        perNightExtras = BigDecimal.valueOf(25)

        when:
        def saved = reservationService.updateReservation(1, edited(existing, 1, LocalDate.of(2026, 7, 12)), FRONT_DESK, "manager1", "1234")

        then: "both changes are saved together"
        1 * reservationRepository.save({ it.guestCount() == 1 && it.checkOutDate() == LocalDate.of(2026, 7, 12) }) >> { Reservation r -> r }

        then: "the PIN is checked once (refusing would undo the save)"
        1 * managerApprovalService.approve(FRONT_DESK, "manager1", "1234") >> APPROVAL

        then: "one approval is recorded, for the whole edit"
        1 * managerApprovalService.record(APPROVAL, FRONT_DESK, "SHORTEN_STAY", 1, 9, { it.compareTo(BigDecimal.valueOf(165)) == 0 },
                { it.contains("guests 2 -> 1") && it.contains("2026-07-13") })

        then: "the refund goes out last: the 165 paid beyond the new 210, once"
        1 * paymentService.refund({ it.id() == 9 }, { it.compareTo(BigDecimal.valueOf(165)) == 0 })
        0 * paymentService.refund(*_)
        0 * managerApprovalService.approve(*_)

        and:
        saved.guestCount() == 1
        saved.checkOutDate() == LocalDate.of(2026, 7, 12)
    }

    def "an approved shortening changes nothing when the manager's PIN is refused"() {
        given:
        def existing = stubEditable(2, true, openFolio(BigDecimal.valueOf(300)))

        when:
        reservationService.updateReservation(1, edited(existing, 1, LocalDate.of(2026, 7, 12)), FRONT_DESK, "frontdesk", "0000")

        then:
        1 * managerApprovalService.approve(FRONT_DESK, "frontdesk", "0000") >> { throw new ManagerApprovalDeniedException() }
        thrown(ManagerApprovalDeniedException)
        // The edit was saved before asking; refusing throws and the transaction undoes it.
        0 * managerApprovalService.record(*_)
        0 * paymentService.refund(*_)
    }

    def "an approved shortening whose refund fails surfaces the failure instead of reporting success"() {
        given:
        def folio = openFolio(BigDecimal.valueOf(300))
        def existing = stubEditable(2, true, folio)
        managerApprovalService.approve(*_) >> APPROVAL
        reservationRepository.save(_) >> { Reservation r -> r }
        paymentService.refund(*_) >> { throw new RuntimeException("Failed to refund 60.00 on folio 9: declined") }

        when:
        reservationService.updateReservation(1, edited(existing, 2, LocalDate.of(2026, 7, 12)), FRONT_DESK, "manager1", "1234")

        then: "the exception reaches the transaction boundary, which rolls back the save and the approval record"
        thrown(RuntimeException)
    }

    def "shortening a checked-in stay to before today is refused before a manager is asked"() {
        given:
        reservationRepository.findById(1) >> Optional.of(reservation(Reservation.ReservationStatus.CHECKED_IN, Reservation.Channel.WALK_IN))
        clock.today = LocalDate.of(2026, 7, 12)
        def incoming = stay(LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 11), Reservation.ReservationStatus.CHECKED_IN)

        when:
        reservationService.updateReservation(1, incoming, FRONT_DESK, "manager1", "1234")

        then:
        def e = thrown(InvalidReservationException)
        e.message.contains("check them out")
        0 * managerApprovalService._
        0 * reservationRepository.save(_)
    }

    def "an approved shortening of an unpaid checked-in stay is recorded but refunds nothing"() {
        given:
        def unpaidCheckedIn = new Reservation(1, 9, 7, 3, 2, LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 13),
                Reservation.ReservationStatus.CHECKED_IN, LocalDateTime.now(), null, Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false,
                LocalDateTime.now(), LocalDateTime.now(), "123456", null)
        reservationRepository.findById(1) >> Optional.of(unpaidCheckedIn)
        folioRepository.findById(9) >> Optional.of(openFolio())
        reservationRepository.findOverlapping(3, _, _) >> []
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        guestRepository.findById(7) >> Optional.empty()
        reservationRepository.save(_) >> { Reservation r -> r }
        clock.today = LocalDate.of(2026, 7, 11)

        when:
        def saved = reservationService.updateReservation(1, edited(unpaidCheckedIn, 1, LocalDate.of(2026, 7, 12)), FRONT_DESK, "manager1", "1234")

        then:
        1 * managerApprovalService.approve(FRONT_DESK, "manager1", "1234") >> APPROVAL
        1 * managerApprovalService.record(APPROVAL, FRONT_DESK, "SHORTEN_STAY", 1, 9, BigDecimal.ZERO, _)
        0 * paymentService.refund(*_)
        saved.checkOutDate() == LocalDate.of(2026, 7, 12)
    }

    def "an estimate lists what each night costs and why"() {
        given:
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, BigDecimal.valueOf(80), LocalDateTime.now(), LocalDateTime.now()))
        activeOverrides = [new RateOverride(3, "NIGHTLY", 1, LocalDate.of(2026, 8, 2), LocalDate.of(2026, 8, 3),
                BigDecimal.valueOf(120), "Fair week", LocalDateTime.now(), LocalDateTime.now())]
        folioService.priceExtras(_, _) >> BigDecimal.ZERO

        when:
        def result = reservationService.estimateTotalWithExtras(Rate.RateType.NIGHTLY, 1, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 3), null, [])

        then:
        result.nights()*.date() == [LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 2)]
        result.nights()*.amount() == [80, 120]
        result.nights()*.basis() == ["BASE", "OVERRIDE:Fair week"]
        result.total() == 200
    }

    // ---------- paper stays ----------

    /** A guest checked in on paper 7/10, leaving 7/14; today (the test clock) is 7/13. */
    private static PaperStayRequest paperStay(BigDecimal paperTotal, PaperStayRequest.Payment payment, BigDecimal amountPaid = null,
                                              LocalDate checkIn = LocalDate.of(2026, 7, 10), LocalDate checkOut = LocalDate.of(2026, 7, 14)) {
        new PaperStayRequest(7, 5, checkIn, checkOut, 1, paperTotal, payment, amountPaid)
    }

    private Folio stubPaperStay(Room.RoomStatus roomStatus = Room.RoomStatus.AVAILABLE) {
        def folio = new Folio(9, Folio.FolioStatus.OPEN, 320.00, null, LocalDateTime.now(), LocalDateTime.now())   // 4 nights x 80
        guestRepository.findById(7) >> Optional.of(regularGuest())
        roomRepository.findById(5) >> Optional.of(new Room(5, 26, 2, roomStatus, null, null, LocalDateTime.now(), LocalDateTime.now()))
        reservationRepository.findOverlapping(5, _, _) >> []
        rateRepository.findByRateTypeAndGuestCount(Rate.RateType.NIGHTLY, 1) >> Optional.of(new Rate(1, "NIGHTLY", 1, 80.00, LocalDateTime.now(), LocalDateTime.now()))
        folioRepository.save(_) >> { Folio f -> new Folio(9, f.status(), f.total(), f.paidAt(), f.createdAt(), f.updatedAt()) }
        reservationRepository.save(_) >> { Reservation r -> new Reservation(1, r.folioId(), r.guestId(), r.roomId(), r.roomTypeId(), r.checkInDate(),
                r.checkOutDate(), r.status(), r.checkedInAt(), r.checkedOutAt(), r.rateType(), r.guestCount(), r.channel(), r.legalHold(),
                r.createdAt(), r.updatedAt(), r.confirmationCode(), r.specialRequests()) }
        onReprice = { Reservation r -> folio }
        folio
    }

    private static Folio totalling(BigDecimal total) {
        new Folio(9, Folio.FolioStatus.OPEN, total, null, LocalDateTime.now(), LocalDateTime.now())
    }

    def "a paper stay paid in full is checked in to its room at the paper price, with the payment recorded and nothing charged or sent"() {
        given:
        stubPaperStay()

        when:
        def saved = reservationService.recordPaperStay(paperStay(300.00, PaperStayRequest.Payment.PAID_IN_FULL))

        then:
        1 * stayCharges.setStayTotal({ it.id() == 1 }, 300.00) >> totalling(300.00)
        1 * paymentService.recordPaymentOutsideSystem({ it.total() == 300.00 }, 1, 300.00)
        0 * paymentService.chargeFullStay(*_)
        0 * smsService._
        0 * emailService._

        and:
        saved.status() == Reservation.ReservationStatus.CHECKED_IN
        saved.roomId() == 5
        saved.checkedInAt() == LocalDate.of(2026, 7, 10).atTime(15, 0)
    }

    def "without a paper price the stay keeps the system's price"() {
        given:
        stubPaperStay()

        when:
        reservationService.recordPaperStay(paperStay(null, PaperStayRequest.Payment.PAID_IN_FULL))

        then:
        0 * stayCharges.setStayTotal(*_)
        1 * paymentService.recordPaymentOutsideSystem({ it.total() == 320.00 }, 1, 320.00)
    }

    def "a partly paid paper stay records what was paid and leaves the rest owing"() {
        given:
        stubPaperStay()

        when:
        reservationService.recordPaperStay(paperStay(300.00, PaperStayRequest.Payment.PARTIAL, 120.00))

        then:
        1 * stayCharges.setStayTotal(_, 300.00) >> totalling(300.00)
        1 * paymentService.recordPaymentOutsideSystem(_, 1, 120.00)
    }

    def "an unpaid paper stay records no payment"() {
        given:
        stubPaperStay()

        when:
        reservationService.recordPaperStay(paperStay(null, PaperStayRequest.Payment.UNPAID))

        then:
        0 * paymentService.recordPaymentOutsideSystem(*_)
    }

    def "a payment larger than the stay is refused"() {
        given:
        stubPaperStay()

        when:
        reservationService.recordPaperStay(paperStay(null, PaperStayRequest.Payment.PARTIAL, 500.00))

        then:
        def e = thrown(InvalidReservationException)
        e.message.contains("more than the stay's total")
        0 * paymentService.recordPaymentOutsideSystem(*_)
    }

    @Unroll
    def "only a guest still staying can be entered (#checkIn to #checkOut, today 7/13)"() {
        given:
        stubPaperStay()

        when:
        reservationService.recordPaperStay(paperStay(null, PaperStayRequest.Payment.UNPAID, null, checkIn, checkOut))

        then:
        def e = thrown(InvalidReservationException)
        e.message.contains("still staying")
        0 * reservationRepository.save(_)

        where:
        checkIn                    | checkOut
        LocalDate.of(2026, 7, 14)  | LocalDate.of(2026, 7, 16)   // hasn't arrived yet
        LocalDate.of(2026, 7, 10)  | LocalDate.of(2026, 7, 13)   // leaves today
    }

    def "a paper stay can't go in a room under maintenance or one already taken"() {
        given:
        stubPaperStay(Room.RoomStatus.MAINTENANCE)

        when:
        reservationService.recordPaperStay(paperStay(null, PaperStayRequest.Payment.UNPAID))

        then:
        def e = thrown(NoRoomAvailableException)
        e.message.contains("maintenance")
        0 * reservationRepository.save(_)
    }
}
