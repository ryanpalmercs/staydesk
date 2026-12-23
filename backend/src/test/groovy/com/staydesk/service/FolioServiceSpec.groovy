package com.staydesk.service

import com.staydesk.audit.AuditService
import com.staydesk.exception.ExtraNotFoundException
import com.staydesk.exception.FolioClosedException
import com.staydesk.exception.FolioNotFoundException
import com.staydesk.model.Extra
import com.staydesk.model.Folio
import com.staydesk.model.FolioItem
import com.staydesk.model.PropertySetting
import com.staydesk.model.Rate
import com.staydesk.model.Reservation
import com.staydesk.repository.ExtraRepository
import com.staydesk.repository.FolioItemRepository
import com.staydesk.repository.FolioRepository
import com.staydesk.repository.ReservationRepository
import spock.lang.Specification

import java.time.LocalDate
import java.time.LocalDateTime

class FolioServiceSpec extends Specification {

    AuditService auditService = Mock()

    FolioRepository folioRepository = Mock()
    FolioItemRepository folioItemRepository = Mock()
    ExtraRepository extraRepository = Mock()
    ReservationRepository reservationRepository = Mock()
    PropertySettingsService propertySettingsService = Mock()

    FolioService service = new FolioService(folioRepository, folioItemRepository, extraRepository,
            reservationRepository, propertySettingsService, auditService)

    private static Folio openFolio() {
        new Folio(1, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, LocalDateTime.now(), LocalDateTime.now())
    }

    private static Reservation reservationFor(LocalDate checkIn, LocalDate checkOut) {
        new Reservation(10, 1, 1, 1, 1, checkIn, checkOut, Reservation.ReservationStatus.CHECKED_IN, null, null,
                Rate.RateType.NIGHTLY, 1, Reservation.Channel.WALK_IN, false,
                LocalDateTime.now(), LocalDateTime.now(), null, null)
    }

    private static Extra flatExtra() {
        new Extra(1, "Late Checkout", null, BigDecimal.valueOf(20), true, Extra.BillingType.FLAT, false, true,
                LocalDateTime.now(), LocalDateTime.now())
    }

    private static Extra perNightExtra() {
        new Extra(2, "Pet Fee", null, BigDecimal.valueOf(25), true, Extra.BillingType.PER_NIGHT, false, true,
                LocalDateTime.now(), LocalDateTime.now())
    }

    // Spock matches setup() stubs first, so a test changes the tax rate through this field.
    String taxRate = "0"

    def setup() {
        propertySettingsService.getProperty("lodging_tax_rate") >> { new PropertySetting("lodging_tax_rate", taxRate, LocalDateTime.now(), LocalDateTime.now()) }
    }

    def "addExtra charges a FLAT extra as price times quantity, without touching the reservation"() {
        given:
        folioRepository.findById(1) >> Optional.of(openFolio())
        extraRepository.findById(1) >> Optional.of(flatExtra())
        folioItemRepository.save(_) >> { it[0] }
        folioRepository.save(_) >> { it[0] }

        when:
        def result = service.addExtra(1, 1, 2)

        then:
        0 * reservationRepository.findByFolioId(_)
        1 * folioItemRepository.save({ it.description() == "LATE CHECKOUT X2" && it.amount().compareTo(BigDecimal.valueOf(40)) == 0 &&
                it.extraId() == 1 && it.quantity() == 2 })
        result.total() == BigDecimal.valueOf(40)
    }

    def "addExtra charges a PER_NIGHT extra as price times quantity times nights of stay"() {
        given:
        folioRepository.findById(1) >> Optional.of(openFolio())
        extraRepository.findById(2) >> Optional.of(perNightExtra())
        reservationRepository.findByFolioId(1) >> [reservationFor(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 4))]
        folioItemRepository.save(_) >> { it[0] }
        folioRepository.save(_) >> { it[0] }

        when:
        def result = service.addExtra(1, 2, 1)

        then:
        3 * folioItemRepository.save({ it.type() == FolioItem.FolioItemType.CHARGE && it.description() == "PET FEE" &&
                it.amount().compareTo(BigDecimal.valueOf(25)) == 0 && it.extraId() == 2 && it.quantity() == 1 })
        result.total() == BigDecimal.valueOf(75)
    }

    def "addExtra multiplies quantity and nights together for a PER_NIGHT extra"() {
        given:
        folioRepository.findById(1) >> Optional.of(openFolio())
        extraRepository.findById(2) >> Optional.of(perNightExtra())
        reservationRepository.findByFolioId(1) >> [reservationFor(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 4))]
        folioItemRepository.save(_) >> { it[0] }
        folioRepository.save(_) >> { it[0] }

        when:
        def result = service.addExtra(1, 2, 2)

        then:
        3 * folioItemRepository.save({ it.type() == FolioItem.FolioItemType.CHARGE && it.description() == "PET FEE X2" &&
                it.amount().compareTo(BigDecimal.valueOf(50)) == 0 && it.extraId() == 2 && it.quantity() == 2 })
        result.total() == BigDecimal.valueOf(150)
    }

    // ---------- quoting extras before they're added (#525) ----------

    def "quoteExtras prices a per-night extra for every night of the stay and a flat one once"() {
        given:
        folioRepository.findById(1) >> Optional.of(openFolio())
        extraRepository.findById(1) >> Optional.of(flatExtra())
        extraRepository.findById(2) >> Optional.of(perNightExtra())
        reservationRepository.findByFolioId(1) >> [reservationFor(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 4))]

        when:
        def quote = service.quoteExtras(1, [new FolioService.ExtraSelection(2, 2), new FolioService.ExtraSelection(1, 1)])

        then:
        quote.lines()*.name() == ["Pet Fee", "Late Checkout"]
        with(quote.lines()[0]) { quantity() == 2 && nights() == 3L && subtotal() == 150 && total() == 150 }
        with(quote.lines()[1]) { quantity() == 1 && nights() == null && subtotal() == 20 && total() == 20 }
        quote.total() == 170
    }

    def "quoteExtras taxes each night separately, the way the nights are posted"() {
        given: "8.72% on 25.00 is 2.18 a night"
        taxRate = "0.0872"
        folioRepository.findById(1) >> Optional.of(openFolio())
        extraRepository.findById(2) >> Optional.of(perNightExtra())
        reservationRepository.findByFolioId(1) >> [reservationFor(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 4))]

        when:
        def line = service.quoteExtras(1, [new FolioService.ExtraSelection(2, 1)]).lines()[0]

        then:
        line.subtotal() == 75.00
        line.tax() == 6.54
        line.total() == 81.54
    }

    def "quoteExtras matches what addExtra posts to the folio"() {
        given:
        taxRate = "0.0872"
        folioRepository.findById(1) >> Optional.of(openFolio())
        extraRepository.findById(2) >> Optional.of(perNightExtra())
        reservationRepository.findByFolioId(1) >> [reservationFor(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 3))]
        folioItemRepository.save(_) >> { it[0] }
        folioRepository.save(_) >> { it[0] }

        expect:
        service.quoteExtras(1, [new FolioService.ExtraSelection(2, 3)]).total() == service.addExtra(1, 2, 3).total()
    }

    def "quoteExtras prices a new booking's extras over its nights, without a folio"() {
        given:
        taxRate = "0.0872"
        extraRepository.findById(2) >> Optional.of(perNightExtra())
        extraRepository.findById(1) >> Optional.of(flatExtra())

        when:
        def quote = service.quoteExtras(2L, [new FolioService.ExtraSelection(2, 1), new FolioService.ExtraSelection(1, 1)])

        then:
        0 * folioRepository.findById(_)
        0 * reservationRepository.findByFolioId(_)
        with(quote.lines()[0]) { nights() == 2L && subtotal() == 50.00 && tax() == 4.36 }
        with(quote.lines()[1]) { nights() == null && subtotal() == 20.00 && tax() == 1.74 }
        quote.total() == 76.10
    }

    def "quoteExtras refuses an extra that's no longer offered"() {
        given:
        folioRepository.findById(1) >> Optional.of(openFolio())
        extraRepository.findById(1) >> Optional.of(new Extra(1, "Old", null, 5, false, Extra.BillingType.FLAT, false, true,
                LocalDateTime.now(), LocalDateTime.now()))

        when:
        service.quoteExtras(1L, [new FolioService.ExtraSelection(1, 1)])

        then:
        thrown(ExtraNotFoundException)
    }

    def "addExtra throws FolioClosedException for a CLOSED folio"() {
        given:
        def closedFolio = new Folio(1, Folio.FolioStatus.CLOSED, BigDecimal.ZERO, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now())
        folioRepository.findById(1) >> Optional.of(closedFolio)

        when:
        service.addExtra(1, 1, 1)

        then:
        thrown(FolioClosedException)
        0 * extraRepository.findById(_)
    }

    def "addExtra throws FolioNotFoundException when the folio does not exist"() {
        given:
        folioRepository.findById(1) >> Optional.empty()

        when:
        service.addExtra(1, 1, 1)

        then:
        thrown(FolioNotFoundException)
    }

    def "addExtra throws ExtraNotFoundException for an inactive extra"() {
        given:
        folioRepository.findById(1) >> Optional.of(openFolio())
        def inactive = new Extra(1, "Retired Extra", null, BigDecimal.TEN, false, Extra.BillingType.FLAT, false, true,
                LocalDateTime.now(), LocalDateTime.now())
        extraRepository.findById(1) >> Optional.of(inactive)

        when:
        service.addExtra(1, 1, 1)

        then:
        thrown(ExtraNotFoundException)
    }


    def "priceExtras sums FLAT extras once and PER_NIGHT extras by nights"() {
        given:
        extraRepository.findById(1) >> Optional.of(flatExtra())
        extraRepository.findById(2) >> Optional.of(perNightExtra())

        when:
        def result = service.priceExtras([
                new FolioService.ExtraSelection(1, 2),
                new FolioService.ExtraSelection(2, 1)
        ], 3)

        then:
        result == BigDecimal.valueOf(115)
    }

    def "postCharge links the CHARGE item to an extra and quantity, but not the TAX item"() {
        given:
        propertySettingsService.getProperty("lodging_tax_rate") >> new PropertySetting("lodging_tax_rate", "0.1", LocalDateTime.now(), LocalDateTime.now())
        folioItemRepository.save(_) >> { it[0] }
        folioRepository.save(_) >> { it[0] }

        when:
        service.postCharge(openFolio(), "Pet Fee x3 nights (extended)", BigDecimal.valueOf(50), 2, 1)

        then:
        1 * folioItemRepository.save({ it.type() == FolioItem.FolioItemType.CHARGE && it.extraId() == 2 && it.quantity() == 1 })
        1 * folioItemRepository.save({ it.type() == FolioItem.FolioItemType.TAX && it.extraId() == null && it.quantity() == null })
    }




}
