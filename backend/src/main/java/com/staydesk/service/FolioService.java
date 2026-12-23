package com.staydesk.service;

import com.staydesk.audit.AuditAction;
import com.staydesk.audit.AuditEvent;
import com.staydesk.audit.AuditService;
import com.staydesk.exception.ExtraNotFoundException;
import com.staydesk.exception.FolioClosedException;
import com.staydesk.exception.FolioNotFoundException;
import com.staydesk.exception.ReservationNotFoundException;
import com.staydesk.model.Extra;
import com.staydesk.model.Folio;
import com.staydesk.model.dto.ExtrasQuote;
import com.staydesk.model.FolioItem;
import com.staydesk.model.Reservation;
import com.staydesk.repository.ExtraRepository;
import com.staydesk.repository.FolioItemRepository;
import com.staydesk.repository.FolioRepository;
import com.staydesk.repository.ReservationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

@Service
public class FolioService {
    private static final Logger LOGGER = LoggerFactory.getLogger(FolioService.class);

    private final FolioRepository folioRepository;
    private final FolioItemRepository folioItemRepository;
    private final ExtraRepository extraRepository;
    private final ReservationRepository reservationRepository;
    private final PropertySettingsService propertySettingsService;
    private final AuditService auditService;

    public FolioService(FolioRepository folioRepository, FolioItemRepository folioItemRepository,
                        ExtraRepository extraRepository, ReservationRepository reservationRepository,
                        PropertySettingsService propertySettingsService, AuditService auditService) {
        this.auditService = auditService;
        this.folioRepository = folioRepository;
        this.folioItemRepository = folioItemRepository;
        this.extraRepository = extraRepository;
        this.reservationRepository = reservationRepository;
        this.propertySettingsService = propertySettingsService;
    }

    private BigDecimal taxOn(BigDecimal amount) {
        String taxRateString = propertySettingsService.getProperty("lodging_tax_rate").value();
        BigDecimal taxRate = BigDecimal.ZERO;

        try {
            taxRate = new BigDecimal(taxRateString);
        } catch (NumberFormatException e) {
            LOGGER.error("Could not parse tax rate from property settings.", e);
        }

        return amount.multiply(taxRate).setScale(2, RoundingMode.HALF_UP);
    }

    public BigDecimal estimateWithTax(BigDecimal amount) {
        return amount.add(taxOn(amount));
    }

    @Transactional
    public Folio postCharge(Folio folio, String description, BigDecimal amount) {
        return postCharge(folio, description, amount, null, null);
    }

    @Transactional
    public Folio postCharge(Folio folio, String description, BigDecimal amount, Integer extraId, Integer quantity) {
        LocalDateTime now = LocalDateTime.now();

        folioItemRepository.save(new FolioItem(0, folio.id(), description, amount, FolioItem.FolioItemType.CHARGE, extraId, quantity, now, now, null));

        BigDecimal tax = taxOn(amount);
        folioItemRepository.save(new FolioItem(0, folio.id(), description + " TAX", tax, FolioItem.FolioItemType.TAX, null, null, now, now, null));

        BigDecimal newTotal = folio.total().add(amount).add(tax);

        return folioRepository.save(new Folio(folio.id(), folio.status(), newTotal, folio.paidAt(), folio.createdAt(), now));
    }

    public record ExtraSelection(int extraId, int quantity) {
    }

    public BigDecimal priceExtras(List<ExtraSelection> selections, long nights) {
        BigDecimal subtotal = BigDecimal.ZERO;

        for (ExtraSelection selection : selections) {
            Extra extra = extraRepository.findById(selection.extraId()).orElseThrow(ExtraNotFoundException::new);
            BigDecimal units = BigDecimal.valueOf(selection.quantity());

            if (extra.billingType() == Extra.BillingType.PER_NIGHT) {
                units = units.multiply(BigDecimal.valueOf(nights));
            }

            subtotal = subtotal.add(extra.price().multiply(units));
        }

        return subtotal;
    }

    /**
     * What adding these extras to the folio would cost, line by line (#525). Worked out exactly as
     * {@link #addExtra} posts them: a per-night extra is posted once per night of the stay, and
     * each posting is taxed (and rounded) separately.
     */
    public ExtrasQuote quoteExtras(int folioId, List<ExtraSelection> selections) {
        Folio folio = folioRepository.findById(folioId).orElseThrow(FolioNotFoundException::new);
        return quoteExtras(nightsOnFolio(folio.id()), selections);
    }

    /** The same, for a stay of {@code nights} that isn't booked yet (a new reservation's extras). */
    public ExtrasQuote quoteExtras(long nights, List<ExtraSelection> selections) {
        List<ExtrasQuote.Line> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;

        for (ExtraSelection selection : selections) {
            Extra extra = extraRepository.findById(selection.extraId()).filter(Extra::active).orElseThrow(ExtraNotFoundException::new);
            BigDecimal perPosting = extra.price().multiply(BigDecimal.valueOf(selection.quantity()));
            Long perNight = extra.billingType() == Extra.BillingType.PER_NIGHT ? nights : null;
            BigDecimal postings = BigDecimal.valueOf(perNight == null ? 1 : perNight);

            BigDecimal subtotal = perPosting.multiply(postings);
            BigDecimal tax = taxOn(perPosting).multiply(postings);
            BigDecimal lineTotal = subtotal.add(tax);

            lines.add(new ExtrasQuote.Line(extra.id(), extra.name(), selection.quantity(), extra.price(), perNight, subtotal, tax, lineTotal));
            total = total.add(lineTotal);
        }

        return new ExtrasQuote(lines, total);
    }

    /** The nights of the stay on this folio, which a per-night extra is charged for. */
    private long nightsOnFolio(int folioId) {
        Reservation reservation = reservationRepository.findByFolioId(folioId).stream()
                                                       .findFirst()
                                                       .orElseThrow(ReservationNotFoundException::new);
        return ChronoUnit.DAYS.between(reservation.checkInDate(), reservation.checkOutDate());
    }

    @Transactional
    public Folio addExtra(int folioId, int extraId, int quantity) {
        Folio folio = folioRepository.findById(folioId).orElseThrow(FolioNotFoundException::new);

        if (folio.status() != Folio.FolioStatus.OPEN) {
            throw new FolioClosedException();
        }

        Extra extra = extraRepository.findById(extraId).orElseThrow(ExtraNotFoundException::new);

        if (!extra.active()) {
            throw new ExtraNotFoundException();
        }

        String description = (quantity > 1 ? extra.name() + " x" + quantity : extra.name()).toUpperCase();
        BigDecimal amount = extra.price().multiply(BigDecimal.valueOf(quantity));

        if (extra.billingType() == Extra.BillingType.PER_NIGHT) {
            long nights = nightsOnFolio(folio.id());

            for (long i = 0; i < nights; i++) {
                folio = postCharge(folio, description, amount, extra.id(), quantity);
            }

            auditService.record(AuditEvent.folio(AuditAction.EXTRA_ADDED, folio.id())
                                          .withAmount(amount.multiply(BigDecimal.valueOf(nights)))
                                          .withDetail("extraId", extra.id()).withDetail("quantity", quantity).withDetail("nights", nights));
            return folio;
        }

        auditService.record(AuditEvent.folio(AuditAction.EXTRA_ADDED, folio.id())
                                      .withAmount(amount)
                                      .withDetail("extraId", extra.id()).withDetail("quantity", quantity));
        return postCharge(folio, description, amount, extra.id(), quantity);
    }

    @Transactional
    public Folio postIncidentCharge(Folio folio, String description, BigDecimal amount) {
        return postCharge(folio, description, amount);
    }
}
