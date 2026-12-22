package com.staydesk.reservation;

import com.staydesk.exception.FolioClosedException;
import com.staydesk.exception.FolioNotFoundException;
import com.staydesk.model.Extra;
import com.staydesk.model.Folio;
import com.staydesk.model.FolioItem;
import com.staydesk.model.Reservation;
import com.staydesk.repository.ExtraRepository;
import com.staydesk.repository.FolioItemRepository;
import com.staydesk.repository.FolioRepository;
import com.staydesk.repository.ReservationRepository;
import com.staydesk.reservation.pricing.NightCharge;
import com.staydesk.reservation.pricing.StayPricing;
import com.staydesk.reservation.pricing.StayQuote;
import com.staydesk.reservation.pricing.StayRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Keeps a reservation's nightly charges on its folio equal to what the stay costs right now, and
 * applies the refund policy's folio side: forfeited first nights and non-refundable unused nights.
 * <p>
 * The folio always carries the whole stay, from booking onward. Any change to a stay (dates, guest
 * count, the guest, an override) calls {@link #reprice}, which replaces that reservation's
 * room-night and per-night-extra lines with fresh ones from {@link StayPricing}. Nothing is patched
 * with adjustment lines, and the folio total is recomputed from its lines, not kept as a running sum.
 */
@Service
public class StayCharges {

    static final String ROOM_DESCRIPTION = "GUEST ROOM";

    // Lines the pre-3.0.0 reconciliation code posted. Repricing replaces them along with the room nights.
    private static final Set<String> LEGACY_ROOM_ADJUSTMENTS = Set.of("ROOM CHARGE RECONCILIATION",
            "GUEST ROOM TIER RECONCILIATION");

    private static final String TAX_SUFFIX = " TAX";

    private final FolioRepository folioRepository;
    private final FolioItemRepository folioItemRepository;
    private final ExtraRepository extraRepository;
    private final ReservationRepository reservationRepository;
    private final StayPricing stayPricing;

    public StayCharges(FolioRepository folioRepository, FolioItemRepository folioItemRepository,
                       ExtraRepository extraRepository, ReservationRepository reservationRepository,
                       StayPricing stayPricing) {
        this.folioRepository = folioRepository;
        this.folioItemRepository = folioItemRepository;
        this.extraRepository = extraRepository;
        this.reservationRepository = reservationRepository;
        this.stayPricing = stayPricing;
    }

    static final String FORFEITED_FIRST_NIGHT = "FORFEITED FIRST NIGHT";
    static final String PAPER_PRICE_ADJUSTMENT = "PAPER PRICE ADJUSTMENT";
    static final String NON_REFUNDABLE_UNUSED_NIGHTS = "NON-REFUNDABLE UNUSED NIGHTS";

    /** Replaces this reservation's nightly lines with the current quote for its stay. */
    @Transactional
    public Folio reprice(Reservation reservation) {
        return replaceStayLines(reservation, stay -> stay.lines(stay.quote().nights(), stay.quote().nights().size()));
    }

    /**
     * Removes this reservation's nightly lines entirely. Used when a cancelled or no-show stay owes
     * nothing for its nights.
     */
    @Transactional
    public Folio removeStay(Reservation reservation) {
        return replaceStayLines(reservation, stay -> List.of());
    }

    /**
     * Replaces this reservation's nightly lines with a single line for the first night, which the
     * guest keeps paying for after a late cancellation or a no-show.
     */
    @Transactional
    public Folio forfeitFirstNight(Reservation reservation) {
        return replaceStayLines(reservation, stay ->
                List.of(stay.line(FORFEITED_FIRST_NIGHT, stay.quote().nights().getFirst().amount())));
    }

    /**
     * A guest leaving before their checkout date: the nights they used stay on the folio at the
     * amounts they were charged, and everything else for the stay (unused room nights and per-night
     * extras) becomes one non-refundable line. The folio total doesn't change; leaving early
     * neither refunds the guest nor charges them more.
     */
    @Transactional
    public Folio departEarly(Reservation reservation, int nightsUsed) {
        return replaceStayLines(reservation, stay -> {
            List<NightCharge> nights = stay.quote().nights();
            int used = Math.max(1, Math.min(nightsUsed, nights.size()));

            List<FolioItem> lines = new ArrayList<>(stay.lines(nights.subList(0, used), used));

            BigDecimal unused = nights.subList(used, nights.size()).stream()
                                      .map(NightCharge::amount)
                                      .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal unusedExtras = stay.extrasPerNight().multiply(BigDecimal.valueOf(nights.size() - used));
            BigDecimal nonRefundable = unused.add(unusedExtras);

            if (nonRefundable.signum() != 0) {
                lines.add(stay.line(NON_REFUNDABLE_UNUSED_NIGHTS, nonRefundable));
            }

            return lines;
        });
    }

    /** What a line builder gets to work with: the stay's current quote and its per-night extras. */
    private record StayContext(Folio folio, Reservation reservation, StayQuote quote, Map<ExtraKey, BigDecimal> perNightExtras,
                               LocalDateTime now) {

        FolioItem line(String description, BigDecimal amount) {
            return new FolioItem(0, folio.id(), description, amount, FolioItem.FolioItemType.CHARGE, null, null, now, now,
                    reservation.id());
        }

        /** Room lines for the given nights, plus each per-night extra once per night. */
        List<FolioItem> lines(List<NightCharge> nights, int extraNights) {
            List<FolioItem> lines = new ArrayList<>();

            for (NightCharge night : nights) {
                lines.add(line(ROOM_DESCRIPTION, night.amount()));
            }

            perNightExtras.forEach((key, unitAmount) -> {
                for (int i = 0; i < extraNights; i++) {
                    lines.add(new FolioItem(0, folio.id(), key.description(), unitAmount, FolioItem.FolioItemType.CHARGE,
                            key.extraId(), key.quantity(), now, now, reservation.id()));
                }
            });

            return lines;
        }

        BigDecimal extrasPerNight() {
            return perNightExtras.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    /**
     * The one place nightly lines change. Removes this reservation's room nights, per-night extras,
     * and any pre-3.0.0 reconciliation and tax lines, writes whatever {@code builder} returns
     * instead, and recomputes the folio total from its lines. Refuses a closed folio.
     */
    private Folio replaceStayLines(Reservation reservation, Function<StayContext, List<FolioItem>> builder) {
        Folio folio = folioRepository.findById(reservation.folioId()).orElseThrow(FolioNotFoundException::new);

        if (folio.status() != Folio.FolioStatus.OPEN) {
            throw new FolioClosedException();
        }

        StayQuote quote = stayPricing.quote(StayRequest.of(reservation));
        List<FolioItem> items = folioItemRepository.findByFolioId(folio.id());
        List<FolioItem> owned = ownedBy(reservation, items);
        Map<ExtraKey, BigDecimal> perNightExtras = perNightExtras(owned);

        Set<String> replacedDescriptions = new HashSet<>();
        replacedDescriptions.add(ROOM_DESCRIPTION);
        perNightExtras.keySet().forEach(key -> replacedDescriptions.add(key.description()));

        List<FolioItem> toRemove = owned.stream()
                                        .filter(item -> isRoomNight(item)
                                                || isPerNightExtraLine(item, perNightExtras)
                                                || isLegacyReconciliation(item)
                                                || isTaxOn(item, replacedDescriptions))
                                        .toList();

        LocalDateTime now = LocalDateTime.now();
        List<FolioItem> fresh = builder.apply(new StayContext(folio, reservation, quote, perNightExtras, now));

        folioItemRepository.deleteAll(toRemove);
        folioItemRepository.saveAll(fresh);

        Set<FolioItem> removed = new HashSet<>(toRemove);
        BigDecimal total = items.stream()
                                .filter(item -> !removed.contains(item))
                                .map(FolioItem::amount)
                                .reduce(BigDecimal.ZERO, BigDecimal::add);
        total = fresh.stream().map(FolioItem::amount).reduce(total, BigDecimal::add);

        return folioRepository.save(new Folio(folio.id(), folio.status(), total, folio.paidAt(), folio.createdAt(), now));
    }

    /**
     * Makes this reservation's share of its folio total {@code target}, by posting one adjustment
     * line for the difference from what's posted now. Used for a stay recorded on paper, whose
     * price may not match the system's. The adjustment is kept when the stay is repriced later
     * (an extension, a guest count change), so the paper price still applies to the original
     * nights and anything added is priced by the rules.
     */
    @Transactional
    public Folio setStayTotal(Reservation reservation, BigDecimal target) {
        Folio folio = folioRepository.findById(reservation.folioId()).orElseThrow(FolioNotFoundException::new);

        if (folio.status() != Folio.FolioStatus.OPEN) {
            throw new FolioClosedException();
        }

        BigDecimal current = ownedBy(reservation, folioItemRepository.findByFolioId(folio.id())).stream()
                                                                                              .map(FolioItem::amount)
                                                                                              .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal difference = target.subtract(current);

        if (difference.signum() == 0) {
            return folio;
        }

        LocalDateTime now = LocalDateTime.now();
        folioItemRepository.save(new FolioItem(0, folio.id(), PAPER_PRICE_ADJUSTMENT, difference, FolioItem.FolioItemType.CHARGE,
                null, null, now, now, reservation.id()));

        return folioRepository.save(new Folio(folio.id(), folio.status(), folio.total().add(difference), folio.paidAt(),
                folio.createdAt(), now));
    }

    /**
     * Reprices a reservation that can still change: CONFIRMED or CHECKED_IN, with an OPEN folio.
     * Anything else is left exactly as it is. For callers reacting to an outside change (a rate
     * override, a guest's pricing flags) that may touch many reservations.
     */
    @Transactional
    public Optional<Folio> repriceIfActive(Reservation reservation) {
        if (reservation.status() != Reservation.ReservationStatus.CONFIRMED
                && reservation.status() != Reservation.ReservationStatus.CHECKED_IN) {
            return Optional.empty();
        }

        boolean folioOpen = folioRepository.findById(reservation.folioId())
                                           .map(folio -> folio.status() == Folio.FolioStatus.OPEN)
                                           .orElse(false);

        return folioOpen ? Optional.of(reprice(reservation)) : Optional.empty();
    }

    /**
     * What this reservation's per-night extras add for each night, at the amounts originally
     * charged. Used to estimate an extension with the same numbers {@link #reprice} will post.
     */
    public BigDecimal perNightExtrasPerNight(Reservation reservation) {
        List<FolioItem> owned = ownedBy(reservation, folioItemRepository.findByFolioId(reservation.folioId()));

        return perNightExtras(owned).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * The folio lines that belong to this reservation. Lines from before 3.0.0 have no reservation
     * id; they're only claimed when this is the folio's only reservation. On a shared folio they're
     * left alone.
     */
    private List<FolioItem> ownedBy(Reservation reservation, List<FolioItem> items) {
        boolean soleReservationOnFolio = reservationRepository.findByFolioId(reservation.folioId()).size() <= 1;

        return items.stream()
                    .filter(item -> Objects.equals(item.reservationId(), reservation.id())
                            || (item.reservationId() == null && soleReservationOnFolio))
                    .toList();
    }

    private record ExtraKey(int extraId, String description, Integer quantity) {
    }

    private static boolean isRoomNight(FolioItem item) {
        return item.type() == FolioItem.FolioItemType.CHARGE && ROOM_DESCRIPTION.equals(item.description());
    }

    private static boolean isLegacyReconciliation(FolioItem item) {
        return item.type() == FolioItem.FolioItemType.ADJUSTMENT && LEGACY_ROOM_ADJUSTMENTS.contains(item.description());
    }

    private static boolean isTaxOn(FolioItem item, Set<String> descriptions) {
        if (item.type() != FolioItem.FolioItemType.TAX || !item.description().endsWith(TAX_SUFFIX)) {
            return false;
        }

        String base = item.description().substring(0, item.description().length() - TAX_SUFFIX.length());
        return descriptions.contains(base) || LEGACY_ROOM_ADJUSTMENTS.contains(base);
    }

    private static boolean isPerNightExtraLine(FolioItem item, Map<ExtraKey, BigDecimal> perNightExtras) {
        return item.type() == FolioItem.FolioItemType.CHARGE && item.extraId() != null
                && perNightExtras.containsKey(new ExtraKey(item.extraId(), item.description(), item.quantity()));
    }

    /**
     * The per-night extras on this reservation, one entry per distinct extra, each with the per-night
     * amount the guest was originally charged. A later catalog price change doesn't reach an
     * existing stay.
     */
    private Map<ExtraKey, BigDecimal> perNightExtras(List<FolioItem> owned) {
        Map<ExtraKey, BigDecimal> extras = new LinkedHashMap<>();
        Map<Integer, Boolean> perNightByExtraId = new LinkedHashMap<>();

        for (FolioItem item : owned) {
            if (item.type() != FolioItem.FolioItemType.CHARGE || item.extraId() == null) {
                continue;
            }

            boolean perNight = perNightByExtraId.computeIfAbsent(item.extraId(), id ->
                    extraRepository.findById(id).map(extra -> extra.billingType() == Extra.BillingType.PER_NIGHT).orElse(false));

            if (perNight) {
                extras.putIfAbsent(new ExtraKey(item.extraId(), item.description(), item.quantity()), item.amount());
            }
        }

        return extras;
    }
}
