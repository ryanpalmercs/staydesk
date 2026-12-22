package com.staydesk.reservation

import com.staydesk.exception.FolioClosedException
import com.staydesk.model.Extra
import com.staydesk.model.Folio
import com.staydesk.model.FolioItem
import com.staydesk.model.Rate
import com.staydesk.model.Reservation
import com.staydesk.repository.ExtraRepository
import com.staydesk.repository.FolioItemRepository
import com.staydesk.repository.FolioRepository
import com.staydesk.repository.ReservationRepository
import com.staydesk.reservation.pricing.NightCharge
import com.staydesk.reservation.pricing.StayPricing
import com.staydesk.reservation.pricing.StayQuote
import com.staydesk.reservation.pricing.StayRequest
import spock.lang.Specification
import spock.lang.Unroll

import java.time.LocalDate
import java.time.LocalDateTime

class StayChargesSpec extends Specification {

    static final LocalDate DEC_1 = LocalDate.of(2026, 12, 1)
    static final LocalDateTime NOW = LocalDateTime.now()
    static final int FOLIO_ID = 1
    static final int RES_ID = 10
    static final int OTHER_RES_ID = 11
    static final int PET_FEE = 2
    static final int LATE_CHECKOUT = 3

    FolioRepository folioRepository = Mock()
    FolioItemRepository folioItemRepository = Mock()
    ExtraRepository extraRepository = Mock()
    ReservationRepository reservationRepository = Mock()

    // A stand-in for the pricing rules: 60.00 a night per guest, so guest count visibly changes the price.
    StayPricing pricing = { StayRequest stay ->
        def nights = (0..<stay.nights()).collect { i -> new NightCharge(stay.checkIn().plusDays(i), 60.00 * stay.guestCount(), "BASE") }
        new StayQuote(Rate.RateType.NIGHTLY, nights, nights*.amount().sum() as BigDecimal)
    } as StayPricing

    StayCharges stayCharges = new StayCharges(folioRepository, folioItemRepository, extraRepository, reservationRepository, pricing)

    List<FolioItem> saved
    List<FolioItem> deleted

    def setup() {
        folioItemRepository.saveAll(_) >> { args -> saved = (args[0] as List); args[0] }
        folioItemRepository.deleteAll(_) >> { args -> deleted = (args[0] as List) }
        folioRepository.save(_) >> { args -> args[0] }
        extraRepository.findById(PET_FEE) >> Optional.of(extra(PET_FEE, "Pet Fee", Extra.BillingType.PER_NIGHT))
        extraRepository.findById(LATE_CHECKOUT) >> Optional.of(extra(LATE_CHECKOUT, "Late Checkout", Extra.BillingType.FLAT))
    }

    private static Folio folio(Folio.FolioStatus status = Folio.FolioStatus.OPEN, BigDecimal storedTotal = 0.00) {
        new Folio(FOLIO_ID, status, storedTotal, null, NOW, NOW)
    }

    private static Reservation reservation(int id, int nights, int guestCount = 1) {
        new Reservation(id, FOLIO_ID, 7, 5, 1, DEC_1, DEC_1.plusDays(nights), Reservation.ReservationStatus.CONFIRMED,
                null, null, Rate.RateType.NIGHTLY, guestCount, Reservation.Channel.WALK_IN, false, NOW, NOW, "123456", null)
    }

    private static Extra extra(int id, String name, Extra.BillingType billingType) {
        new Extra(id, name, null, 25.00, true, billingType, false, true, NOW, NOW)
    }

    private static int nextId = 100

    private static FolioItem line(String description, BigDecimal amount, FolioItem.FolioItemType type = FolioItem.FolioItemType.CHARGE,
                                  Integer reservationId = RES_ID, Integer extraId = null, Integer quantity = null) {
        new FolioItem(nextId++, FOLIO_ID, description, amount, type, extraId, quantity, NOW, NOW, reservationId)
    }

    private static List<FolioItem> roomNights(int count, BigDecimal amount, Integer reservationId = RES_ID) {
        (1..count).collect { line("GUEST ROOM", amount, FolioItem.FolioItemType.CHARGE, reservationId) }
    }

    private void onFolio(Folio folio, List<FolioItem> items, List<Reservation> reservationsOnFolio) {
        folioRepository.findById(FOLIO_ID) >> Optional.of(folio)
        folioItemRepository.findByFolioId(FOLIO_ID) >> items
        reservationRepository.findByFolioId(FOLIO_ID) >> reservationsOnFolio
    }

    def "a new booking gets one room line per night and the folio total equals the quote"() {
        given:
        def res = reservation(RES_ID, 3)
        onFolio(folio(), [], [res])

        when:
        def result = stayCharges.reprice(res)

        then:
        saved.size() == 3
        saved.every { it.description() == "GUEST ROOM" && it.type() == FolioItem.FolioItemType.CHARGE && it.reservationId() == RES_ID }
        saved*.amount() == [60.00, 60.00, 60.00]
        result.total() == 180.00
    }

    def "lengthening a stay replaces the room lines instead of posting an adjustment"() {
        given:
        def existing = roomNights(3, 60.00)
        def res = reservation(RES_ID, 8)
        onFolio(folio(Folio.FolioStatus.OPEN, 180.00), existing, [res])

        when:
        def result = stayCharges.reprice(res)

        then:
        deleted as Set == existing as Set
        saved.size() == 8
        saved.every { it.type() == FolioItem.FolioItemType.CHARGE }
        result.total() == 480.00
    }

    def "changing the guest count reprices every night"() {
        given:
        def existing = roomNights(3, 60.00)
        def res = reservation(RES_ID, 3, 2)
        onFolio(folio(), existing, [res])

        when:
        def result = stayCharges.reprice(res)

        then:
        saved*.amount() == [120.00, 120.00, 120.00]
        result.total() == 360.00
    }

    def "per-night extras follow the number of nights at the amount originally charged; flat extras stay put"() {
        given:
        def pet = (1..3).collect { line("PET FEE", 20.00, FolioItem.FolioItemType.CHARGE, RES_ID, PET_FEE, 1) }
        def lateCheckout = line("LATE CHECKOUT", 25.00, FolioItem.FolioItemType.CHARGE, RES_ID, LATE_CHECKOUT, 1)
        def existing = roomNights(3, 60.00) + pet + [lateCheckout]
        def res = reservation(RES_ID, 5)
        onFolio(folio(), existing, [res])

        when:
        def result = stayCharges.reprice(res)

        then: "the catalog says 25.00, but this guest was charged 20.00 a night"
        saved.count { it.description() == "PET FEE" && it.amount() == 20.00 && it.extraId() == PET_FEE } == 5
        saved.count { it.description() == "GUEST ROOM" } == 5
        !deleted.contains(lateCheckout)
        result.total() == 5 * 60.00 + 5 * 20.00 + 25.00
    }

    def "a closed folio is never repriced"() {
        given:
        def res = reservation(RES_ID, 3)
        onFolio(folio(Folio.FolioStatus.CLOSED), roomNights(3, 60.00), [res])

        when:
        stayCharges.reprice(res)

        then:
        thrown(FolioClosedException)
        saved == null
        deleted == null
    }

    def "on a shared multi-room folio, repricing one room leaves the other room's lines alone"() {
        given:
        def mine = roomNights(2, 60.00, RES_ID)
        def theirs = roomNights(2, 75.00, OTHER_RES_ID)
        def res = reservation(RES_ID, 4)
        onFolio(folio(), mine + theirs, [res, reservation(OTHER_RES_ID, 2)])

        when:
        def result = stayCharges.reprice(res)

        then:
        deleted as Set == mine as Set
        saved.size() == 4
        result.total() == 4 * 60.00 + 2 * 75.00
    }

    def "the folio total is recomputed from its lines, not carried over from the stored total"() {
        given:
        def incident = line("TOWEL DAMAGE", 40.00, FolioItem.FolioItemType.CHARGE, null)
        def res = reservation(RES_ID, 2)
        onFolio(folio(Folio.FolioStatus.OPEN, 999.99), roomNights(2, 60.00) + [incident], [res])

        when:
        def result = stayCharges.reprice(res)

        then:
        !deleted.contains(incident)
        result.total() == 160.00
    }

    def "on a folio with one reservation, pre-3.0.0 room, tax and reconciliation lines are cleared"() {
        given:
        def legacy = [
                line("GUEST ROOM", 60.00, FolioItem.FolioItemType.CHARGE, null),
                line("GUEST ROOM TAX", 0.00, FolioItem.FolioItemType.TAX, null),
                line("GUEST ROOM", 60.00, FolioItem.FolioItemType.CHARGE, null),
                line("GUEST ROOM TAX", 0.00, FolioItem.FolioItemType.TAX, null),
                line("ROOM CHARGE RECONCILIATION", -12.40, FolioItem.FolioItemType.ADJUSTMENT, null),
                line("ROOM CHARGE RECONCILIATION TAX", 0.00, FolioItem.FolioItemType.TAX, null),
                line("GUEST ROOM TIER RECONCILIATION", 5.00, FolioItem.FolioItemType.ADJUSTMENT, null),
        ]
        def res = reservation(RES_ID, 2)
        onFolio(folio(), legacy, [res])

        when:
        def result = stayCharges.reprice(res)

        then:
        deleted as Set == legacy as Set
        saved.size() == 2
        result.total() == 120.00
    }

    def "on a shared folio, pre-3.0.0 lines with no reservation id are left alone"() {
        given:
        def unowned = roomNights(2, 60.00, null)
        def res = reservation(RES_ID, 2)
        onFolio(folio(), unowned, [res, reservation(OTHER_RES_ID, 2)])

        when:
        def result = stayCharges.reprice(res)

        then:
        deleted.isEmpty()
        result.total() == 240.00
    }

    def "repricing never posts tax lines"() {
        given:
        def res = reservation(RES_ID, 3)
        onFolio(folio(), [], [res])

        when:
        stayCharges.reprice(res)

        then:
        saved.every { it.type() == FolioItem.FolioItemType.CHARGE }
    }

    def "repriceIfActive reprices a CONFIRMED or CHECKED_IN stay on an open folio"() {
        given:
        def res = new Reservation(RES_ID, FOLIO_ID, 7, 5, 1, DEC_1, DEC_1.plusDays(2), status, null, null, Rate.RateType.NIGHTLY, 1,
                Reservation.Channel.WALK_IN, false, NOW, NOW, "123456", null)
        onFolio(folio(), [], [res])

        when:
        def result = stayCharges.repriceIfActive(res)

        then:
        result.isPresent()
        result.get().total() == 120.00

        where:
        status << [Reservation.ReservationStatus.CONFIRMED, Reservation.ReservationStatus.CHECKED_IN]
    }

    @Unroll
    def "repriceIfActive leaves a #status stay alone"() {
        given:
        def res = new Reservation(RES_ID, FOLIO_ID, 7, 5, 1, DEC_1, DEC_1.plusDays(2), status, null, null, Rate.RateType.NIGHTLY, 1,
                Reservation.Channel.WALK_IN, false, NOW, NOW, "123456", null)
        onFolio(folio(), roomNights(2, 60.00), [res])

        when:
        def result = stayCharges.repriceIfActive(res)

        then:
        result.isEmpty()
        saved == null
        deleted == null

        where:
        status << [Reservation.ReservationStatus.CHECKED_OUT, Reservation.ReservationStatus.CANCELLED, Reservation.ReservationStatus.NO_SHOW]
    }

    def "repriceIfActive leaves a stay on a closed folio alone instead of failing"() {
        given:
        def res = reservation(RES_ID, 2)
        onFolio(folio(Folio.FolioStatus.CLOSED), roomNights(2, 60.00), [res])

        when:
        def result = stayCharges.repriceIfActive(res)

        then:
        result.isEmpty()
        noExceptionThrown()
        saved == null
    }

    def "perNightExtrasPerNight sums this reservation's per-night extras at the amounts originally charged"() {
        given: "two pet-fee nights at 20.00, plus a flat extra and another room's per-night extra"
        def mine = (1..2).collect { line("PET FEE", 20.00, FolioItem.FolioItemType.CHARGE, RES_ID, PET_FEE, 1) }
        def flat = line("LATE CHECKOUT", 25.00, FolioItem.FolioItemType.CHARGE, RES_ID, LATE_CHECKOUT, 1)
        def theirs = line("PET FEE", 30.00, FolioItem.FolioItemType.CHARGE, OTHER_RES_ID, PET_FEE, 1)
        def res = reservation(RES_ID, 2)
        onFolio(folio(), mine + [flat, theirs], [res, reservation(OTHER_RES_ID, 2)])

        expect:
        stayCharges.perNightExtrasPerNight(res) == 20.00
    }

    def "removeStay takes this reservation's nights and per-night extras off the folio and keeps everything else"() {
        given:
        def pet = (1..3).collect { line("PET FEE", 20.00, FolioItem.FolioItemType.CHARGE, RES_ID, PET_FEE, 1) }
        def incident = line("TOWEL DAMAGE", 40.00, FolioItem.FolioItemType.CHARGE, null)
        def res = reservation(RES_ID, 3)
        onFolio(folio(), roomNights(3, 60.00) + pet + [incident], [res])

        when:
        def result = stayCharges.removeStay(res)

        then:
        saved.isEmpty()
        deleted.size() == 6
        !deleted.contains(incident)
        result.total() == 40.00
    }

    def "forfeitFirstNight replaces the stay with one line for the first night"() {
        given:
        def res = reservation(RES_ID, 3)
        onFolio(folio(), roomNights(3, 60.00), [res])

        when:
        def result = stayCharges.forfeitFirstNight(res)

        then:
        saved.size() == 1
        saved[0].description() == "FORFEITED FIRST NIGHT"
        saved[0].amount() == 60.00
        saved[0].reservationId() == RES_ID
        result.total() == 60.00
    }

    def "departEarly keeps the nights used at their charged amounts, makes the rest non-refundable, and leaves the total unchanged"() {
        given: "a 5-night stay with a per-night pet fee, leaving after 2 nights"
        def pet = (1..5).collect { line("PET FEE", 20.00, FolioItem.FolioItemType.CHARGE, RES_ID, PET_FEE, 1) }
        def res = reservation(RES_ID, 5)
        onFolio(folio(), roomNights(5, 60.00) + pet, [res])

        when:
        def result = stayCharges.departEarly(res, 2)

        then:
        saved.count { it.description() == "GUEST ROOM" } == 2
        saved.count { it.description() == "PET FEE" } == 2
        def nonRefundable = saved.find { it.description() == "NON-REFUNDABLE UNUSED NIGHTS" }
        nonRefundable.amount() == 3 * 60.00 + 3 * 20.00
        nonRefundable.reservationId() == RES_ID
        result.total() == 5 * 60.00 + 5 * 20.00
    }

    def "departEarly with every night used posts no non-refundable line"() {
        given:
        def res = reservation(RES_ID, 2)
        onFolio(folio(), roomNights(2, 60.00), [res])

        when:
        stayCharges.departEarly(res, 2)

        then:
        saved.size() == 2
        saved.every { it.description() == "GUEST ROOM" }
    }

    private static StayQuote quoteOf(int nights, BigDecimal total) {
        def charges = (0..<nights).collect { i -> new NightCharge(LocalDate.of(2026, 7, 10).plusDays(i), total / nights, "BASE") }
        new StayQuote(Rate.RateType.NIGHTLY, charges, total)
    }

    @Unroll
    def "refundDue for #before.nights().size() nights at #before.total() -> #after.nights().size() at #after.total() with #extras/night extras is #expected"() {
        expect:
        StayCharges.refundDue(before, after, extras).compareTo(expected) == 0

        where:
        before                  | after                   | extras || expected
        quoteOf(3, 240.00)      | quoteOf(2, 160.00)      | 25.00  || 105.00   // shortened: a night plus its extras
        quoteOf(3, 300.00)      | quoteOf(2, 160.00)      | 25.00  || 165.00   // shortened and cheaper rate together
        quoteOf(3, 300.00)      | quoteOf(3, 240.00)      | 25.00  || 60.00    // same nights, cheaper: no extras back
        quoteOf(2, 160.00)      | quoteOf(3, 240.00)      | 25.00  || 0.00     // extended: nothing owed back
        quoteOf(3, 240.00)      | quoteOf(3, 300.00)      | 0.00   || 0.00     // pricier: never negative
    }
}
