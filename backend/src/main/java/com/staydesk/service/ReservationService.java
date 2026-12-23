package com.staydesk.service;

import com.staydesk.audit.AuditAction;
import com.staydesk.audit.AuditEvent;
import com.staydesk.audit.AuditService;
import com.staydesk.exception.ApprovalRequiredException;
import com.staydesk.exception.DateConflictException;
import com.staydesk.exception.FolioNotFoundException;
import com.staydesk.exception.InvalidReservationException;
import com.staydesk.exception.ReservationNotFoundException;
import com.staydesk.exception.RoomNotFoundException;
import com.staydesk.exception.RoomTypeNotFoundException;
import com.staydesk.exception.RoomTypeUnavailableException;
import com.staydesk.exception.StayAlreadySettledException;
import com.staydesk.exception.RoomUnavailableException;
import com.staydesk.model.EncryptedString;
import com.staydesk.model.Folio;
import com.staydesk.model.Guest;
import com.staydesk.model.Rate;
import com.staydesk.model.Reservation;
import com.staydesk.model.Room;
import com.staydesk.model.RoomType;
import com.staydesk.model.dto.BillingAddress;
import com.staydesk.model.dto.CheckInEstimateResponse;
import com.staydesk.model.dto.StayBalance;
import com.staydesk.model.dto.ReservationEstimateResponse;
import com.staydesk.model.ManagerApprovalRecord;
import com.staydesk.model.request.CreateMultiRoomReservationRequest;
import com.staydesk.model.request.PaperStayRequest;
import com.staydesk.exception.GuestNotFoundException;
import com.staydesk.exception.NoRoomAvailableException;
import com.staydesk.payment.PaymentSource;
import com.staydesk.payment.PaymentSourceResolver;
import com.staydesk.provider.ProviderFactory;
import com.staydesk.repository.FolioRepository;
import com.staydesk.repository.GuestRepository;
import com.staydesk.repository.ReservationRepository;
import com.staydesk.repository.RoomRepository;
import com.staydesk.repository.RoomTypeAvailabilityRepository;
import com.staydesk.repository.RoomTypeRepository;
import com.staydesk.reservation.StayCharges;
import com.staydesk.reservation.pricing.StayPricing;
import com.staydesk.reservation.pricing.StayQuote;
import com.staydesk.reservation.pricing.StayRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Objects;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class ReservationService {

    private final ReservationRepository reservationRepository;
    private final RoomRepository roomRepository;
    private final RoomTypeRepository roomTypeRepository;
    private final RoomTypeAvailabilityRepository roomTypeAvailabilityRepository;
    private final FolioRepository folioRepository;
    private final StayPricing stayPricing;
    private final StayCharges stayCharges;
    private final PaymentService paymentService;
    private final FolioService folioService;
    private final GuestRepository guestRepository;
    private final SmsService smsService;
    private final EmailService emailService;
    private final ProviderFactory providerFactory;
    private final PaymentSourceResolver paymentSourceResolver;
    private final ManagerApprovalService managerApprovalService;
    private final Clock clock;
    private final AuditService auditService;

    private static final int STANDARD_CHECK_IN_HOUR = 15;

    public ReservationService(ReservationRepository reservationRepository, RoomRepository roomRepository,
                              RoomTypeRepository roomTypeRepository, RoomTypeAvailabilityRepository roomTypeAvailabilityRepository,
                              FolioRepository folioRepository, StayPricing stayPricing, StayCharges stayCharges,
                              PaymentService paymentService, FolioService folioService, GuestRepository guestRepository,
                              SmsService smsService, EmailService emailService, ProviderFactory providerFactory,
                              PaymentSourceResolver paymentSourceResolver,
                              ManagerApprovalService managerApprovalService, Clock clock,
                              AuditService auditService) {
        this.reservationRepository = reservationRepository;
        this.roomRepository = roomRepository;
        this.roomTypeRepository = roomTypeRepository;
        this.roomTypeAvailabilityRepository = roomTypeAvailabilityRepository;
        this.folioRepository = folioRepository;
        this.stayPricing = stayPricing;
        this.stayCharges = stayCharges;
        this.paymentService = paymentService;
        this.folioService = folioService;
        this.guestRepository = guestRepository;
        this.smsService = smsService;
        this.emailService = emailService;
        this.providerFactory = providerFactory;
        this.paymentSourceResolver = paymentSourceResolver;
        this.managerApprovalService = managerApprovalService;
        this.clock = clock;
        this.auditService = auditService;
    }

    private StayQuote quote(Reservation reservation) {
        return stayPricing.quote(StayRequest.of(reservation));
    }

    private StayQuote quote(LocalDate checkInDate, LocalDate checkOutDate, int guestCount, Integer roomTypeId, Integer guestId) {
        if (!checkOutDate.isAfter(checkInDate)) {
            throw new InvalidReservationException();
        }

        return stayPricing.quote(new StayRequest(checkInDate, checkOutDate, guestCount, roomTypeId, guestId));
    }

    private String resolveGuestEmail(Integer guestId) {
        if (guestId == null) {
            return null;
        }

        return guestRepository.findById(guestId)
                              .map(Guest::email)
                              .map(EncryptedString::value)
                              .orElse(null);
    }

    public String resolveGuestEmailForReservation(int reservationId) {
        return reservationRepository.findById(reservationId)
                                    .map(Reservation::guestId)
                                    .map(this::resolveGuestEmail)
                                    .orElse(null);
    }

    public String resolveGuestEmailForFolio(int folioId) {
        return reservationRepository.findByFolioId(folioId).stream()
                                    .findFirst()
                                    .map(Reservation::guestId)
                                    .map(this::resolveGuestEmail)
                                    .orElse(null);
    }

    private String generateUniqueConfirmationCode() {
        String code;

        do {
            code = ConfirmationCodeGenerator.generate();
        } while (reservationRepository.existsByConfirmationCode(code));

        return code;
    }

    /**
     * Room types unavailable for the given date range, so the frontend can disable them in the
     * room-type dropdown and surface a capacity conflict before committing to a booking - instead
     * of only at the final createReservation call, which can be deferred behind a pay-timing step
     * for future-dated/phone bookings.
     */
    public List<Integer> getUnavailableRoomTypeIds(LocalDate checkInDate, LocalDate checkOutDate, Integer excludingReservationId) {
        return roomTypeRepository.findAll().stream()
                                  .filter(roomType -> !isRoomTypeAvailable(roomType, checkInDate, checkOutDate, excludingReservationId))
                                  .map(RoomType::id)
                                  .toList();
    }

    private boolean isRoomTypeAvailable(RoomType roomType, LocalDate checkInDate, LocalDate checkOutDate, Integer excludingReservationId) {
        return roomTypeAvailabilityRepository.isAvailableForRange(roomType.id(), checkInDate, checkOutDate, excludingReservationId);
    }

    private void checkRoomTypeAvailability(RoomType roomType, LocalDate checkInDate, LocalDate checkOutDate) {
        if (!isRoomTypeAvailable(roomType, checkInDate, checkOutDate, null)) {
            throw new RoomTypeUnavailableException();
        }
    }

    @Transactional
    public Reservation createReservation(Reservation reservation, String roomPaymentMethodId, List<FolioService.ExtraSelection> extras) {
        return createReservation(reservation, roomPaymentMethodId, extras, null);
    }

    public Reservation createReservation(Reservation reservation, String roomPaymentMethodId, List<FolioService.ExtraSelection> extras,
                                         BillingAddress billingAddress) {
        LocalDateTime now = LocalDateTime.now();

        Folio folio = folioRepository.save(new Folio(0, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, now, now));

        boolean chargeRoomNow = roomPaymentMethodId != null;

        ReservationDraftResult result = createReservationOnFolio(folio, reservation);
        Reservation savedReservation = result.reservation();
        Folio updatedFolio = result.folio();

        for (FolioService.ExtraSelection selection : Optional.ofNullable(extras).orElse(List.of())) {
            updatedFolio = folioService.addExtra(updatedFolio.id(), selection.extraId(), selection.quantity());
        }

        boolean chargeableChannel = savedReservation.channel().equals(Reservation.Channel.PHONE)
                || savedReservation.channel().equals(Reservation.Channel.ONLINE);

        boolean chargedNow = chargeableChannel && chargeRoomNow;

        if (chargedNow) {
            paymentService.chargeFullStay(updatedFolio, updatedFolio.total(), providerFactory.getPaymentProviderName(), roomPaymentMethodId,
                    resolveGuestEmail(savedReservation.guestId()), billingAddress);
        }

        auditService.record(AuditEvent.reservation(AuditAction.BOOKED, savedReservation)
                                      .withAmount(chargedNow ? updatedFolio.total() : null)
                                      .withDetail("channel", savedReservation.channel().name()));

        if (savedReservation.guestId() != null && savedReservation.channel() != Reservation.Channel.WALK_IN) {
            guestRepository.findById(savedReservation.guestId()).ifPresent(guest -> {
                if (guest.smsConsent()) {
                    smsService.sendConfirmation(guest, savedReservation);
                }

                emailService.sendConfirmation(guest, savedReservation);
            });
        }

        return savedReservation;
    }

    @Transactional
    public List<Reservation> createMultiRoomReservation(int guestId,
                                                        List<CreateMultiRoomReservationRequest.RoomLine> rooms,
                                                        LocalDate checkInDate, LocalDate checkOutDate,
                                                        Rate.RateType rateType, int guestCount,
                                                        Reservation.Channel channel, String roomPaymentMethodId) {
        if (rooms == null || rooms.isEmpty()) {
            throw new InvalidReservationException();
        }

        LocalDateTime now = LocalDateTime.now();

        Folio folio = folioRepository.save(new Folio(0, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, now, now));

        List<Reservation> savedReservations = new ArrayList<>();
        BigDecimal combinedAmount = BigDecimal.ZERO;

        for (CreateMultiRoomReservationRequest.RoomLine roomLine : rooms) {
            for (int i = 0; i < roomLine.quantity(); i++) {
                Reservation draft = new Reservation(0, 0, guestId, null, roomLine.roomTypeId(), checkInDate, checkOutDate,
                        Reservation.ReservationStatus.CONFIRMED, null, null, rateType, guestCount, channel, false, now, now, null, null);

                ReservationDraftResult result = createReservationOnFolio(folio, draft);
                folio = result.folio();
                savedReservations.add(result.reservation());
                combinedAmount = combinedAmount.add(result.estimatedStayAmount());
            }
        }

        if (channel.equals(Reservation.Channel.PHONE)) {
            paymentService.chargeFullStay(folio, combinedAmount, providerFactory.getPaymentProviderName(), roomPaymentMethodId,
                    resolveGuestEmail(guestId));
        }

        guestRepository.findById(guestId)
                       .filter(Guest::smsConsent)
                       .filter(g -> channel != Reservation.Channel.WALK_IN)
                       .ifPresent(guest -> smsService.sendConfirmation(guest, savedReservations.get(0)));

        savedReservations.forEach(r -> auditService.record(AuditEvent.reservation(AuditAction.BOOKED, r)
                                                                   .withDetail("channel", r.channel().name())
                                                                   .withDetail("multiRoomBooking", true)));

        return savedReservations;
    }

    /**
     * Saves a new CONFIRMED reservation on the given folio and posts the whole stay to it. The rate
     * tier comes from the number of nights; whatever tier or status the caller sent is ignored.
     */
    private ReservationDraftResult createReservationOnFolio(Folio folio, Reservation reservation) {
        LocalDateTime now = LocalDateTime.now();

        RoomType roomType = roomTypeRepository.findById(reservation.roomTypeId())
                                              .orElseThrow(RoomTypeNotFoundException::new);

        StayQuote quote = quote(reservation.checkInDate(), reservation.checkOutDate(), reservation.guestCount(), roomType.id(),
                reservation.guestId());

        checkRoomTypeAvailability(roomType, reservation.checkInDate(), reservation.checkOutDate());

        String confirmationCode = generateUniqueConfirmationCode();

        Reservation savedReservation = reservationRepository.save(new Reservation(0, folio.id(), reservation.guestId(), null, roomType.id(),
                reservation.checkInDate(), reservation.checkOutDate(), Reservation.ReservationStatus.CONFIRMED, null, null,
                quote.tier(), reservation.guestCount(), reservation.channel(), reservation.legalHold(), now, now,
                confirmationCode, reservation.specialRequests()));

        Folio updatedFolio = stayCharges.reprice(savedReservation);

        return new ReservationDraftResult(savedReservation, updatedFolio, quote.total());
    }

    /** What a reservation's folio totals, what's been paid toward it, and what's still owed (#355). */
    public StayBalance balance(int reservationId) {
        Reservation reservation = reservationRepository.findById(reservationId).orElseThrow(ReservationNotFoundException::new);
        Folio folio = folioRepository.findById(reservation.folioId()).orElseThrow(FolioNotFoundException::new);

        return balanceOf(folio);
    }

    private StayBalance balanceOf(Folio folio) {
        return new StayBalance(folio.total(), paymentService.amountPaid(folio.id()), paymentService.balanceDue(folio),
                paymentService.hasUsableCardOnFile(folio.id()));
    }

    /**
     * Takes a payment toward what a booked or checked-in stay owes (#355): the whole balance, or
     * part of it when {@code amount} is given. Charges what's on the folio (a paper stay's price,
     * an override, extras) less what's been paid; it doesn't reprice the stay. {@code payment} is
     * empty when the money was taken outside the system (cash, the standalone terminal) and is
     * only recorded.
     */
    @Transactional
    public StayBalance collectPayment(int reservationId, Optional<PaymentSource> payment, BigDecimal amount) {
        Reservation reservation = reservationRepository.findById(reservationId).orElseThrow(ReservationNotFoundException::new);

        if (reservation.status() != Reservation.ReservationStatus.CONFIRMED
            && reservation.status() != Reservation.ReservationStatus.CHECKED_IN) {
            throw new InvalidReservationException("Only a booked or checked-in stay can be paid toward. This reservation is "
                    + reservation.status().name().toLowerCase(Locale.US).replace('_', ' ') + ".");
        }

        Folio folio = folioRepository.findById(reservation.folioId()).orElseThrow(FolioNotFoundException::new);
        BigDecimal owed = paymentService.balanceDue(folio);

        if (owed.signum() <= 0) {
            throw new StayAlreadySettledException();
        }

        BigDecimal paying = amount == null ? owed : amount;

        if (paying.signum() <= 0) {
            throw new InvalidReservationException("The amount must be more than $0.00.");
        }

        if (paying.compareTo(owed) > 0) {
            throw new InvalidReservationException("That's more than the $" + owed.setScale(2, RoundingMode.HALF_UP) + " owed.");
        }

        String email = resolveGuestEmail(reservation.guestId());
        String method;

        if (payment.isEmpty()) {
            paymentService.recordPaymentOutsideSystem(folio, reservationId, paying);
            method = "paid outside the system";
        } else if (payment.get() instanceof PaymentSource.CardOnFile) {
            paymentService.chargeExtraToCardOnFile(folio, paying, "Payment toward stay", email);
            method = "card on file";
        } else {
            PaymentSourceResolver.ResolvedPayment resolved = paymentSourceResolver.resolve(payment.get());
            paymentService.chargeFullStay(folio, paying, resolved.providerName(), resolved.token(), email);
            method = payment.get() instanceof PaymentSource.Terminal ? "terminal" : "card";
        }

        auditService.record(AuditEvent.reservation(AuditAction.CHARGED, reservation)
                                      .withAmount(paying)
                                      .withDetail("for", "payment toward stay")
                                      .withDetail("method", method));

        return balanceOf(folio);
    }

    /** {@code rateType} is accepted for API compatibility and ignored: the tier comes from the nights. */
    public ReservationEstimateResponse estimateTotal(Rate.RateType rateType, int guestCount, LocalDate checkInDate,
                                                     LocalDate checkOutDate, Integer guestId) {
        StayQuote quote = quote(checkInDate, checkOutDate, guestCount, null, guestId);

        return new ReservationEstimateResponse(quote.total(), BigDecimal.ZERO, quote.total(), quote.nights());
    }

    public ReservationEstimateResponse estimateTotalWithExtras(Rate.RateType rateType, int guestCount, LocalDate checkInDate,
                                                               LocalDate checkOutDate, Integer guestId,
                                                               List<FolioService.ExtraSelection> extraSelections) {
        StayQuote quote = quote(checkInDate, checkOutDate, guestCount, null, guestId);

        long nights = ChronoUnit.DAYS.between(checkInDate, checkOutDate);
        BigDecimal total = quote.total().add(folioService.priceExtras(extraSelections, nights));

        return new ReservationEstimateResponse(total, BigDecimal.ZERO, total, quote.nights());
    }

    /**
     * Applies an edit. Only the stay's facts are taken from {@code changes}: dates, guest count, room
     * type, guest and special requests. Status, check-in/out timestamps, channel, creation time and
     * rate tier always come from the server. A checked-in guest's check-in date and room type are
     * locked (use Move Room to change rooms). A checked-in or paid stay can be lengthened here but
     * not shortened without a manager (see the approving overload), or checkout for leaving early.
     * A stay that's over can't be edited.
     */
    @Transactional
    public Reservation updateReservation(int id, Reservation changes) {
        return updateReservation(id, changes, null, null, null);
    }

    /**
     * As {@link #updateReservation(int, Reservation)}, with a manager's approval for an edit that
     * needs one: shortening a checked-in or paid stay (the checkout date moves earlier), or lowering
     * a paid stay's total (a lower guest count, a cheaper room type, cheaper dates). One approval
     * covers the whole edit, so shortening plus a guest change is a single save: every check runs
     * first, the PIN is checked once, the changes are saved and recorded, and the refund (the
     * combined difference, if the room was paid) goes out last. If anything is refused or fails,
     * nothing changes. Edits that need no approval ignore the credentials.
     */
    @Transactional
    public Reservation updateReservation(int id, Reservation changes, UUID requesterEmployeeId, String approverUsername,
                                         String approverPin) {
        Reservation existing = reservationRepository.findById(id)
                                                    .orElseThrow(ReservationNotFoundException::new);

        switch (existing.status()) {
            case CHECKED_OUT, CANCELLED, NO_SHOW -> throw new InvalidReservationException();
            default -> { }
        }

        // A checked-in guest's check-in date and room type are locked (Move Room changes rooms).
        if (existing.status() == Reservation.ReservationStatus.CHECKED_IN && !changes.checkInDate().equals(existing.checkInDate())) {
            throw new InvalidReservationException("A checked-in guest's check-in date can't change.");
        }

        if (existing.status() == Reservation.ReservationStatus.CHECKED_IN && !Objects.equals(changes.roomTypeId(), existing.roomTypeId())) {
            throw new InvalidReservationException("Use Change Room to move a checked-in guest.");
        }

        // Shortening a stay that's checked in or already paid would quietly drop money, so it needs
        // a manager and refunds the removed nights; leaving early goes through checkout instead.
        // An unpaid booking can still be shortened freely.
        boolean checkedIn = existing.status() == Reservation.ReservationStatus.CHECKED_IN;
        boolean shortening = ChronoUnit.DAYS.between(changes.checkInDate(), changes.checkOutDate())
                < ChronoUnit.DAYS.between(existing.checkInDate(), existing.checkOutDate());

        boolean paid = paymentService.hasPaid(existing.folioId());
        boolean shorteningNeedsManager = shortening && (checkedIn || paid);

        if (shorteningNeedsManager) {
            if (!changes.checkInDate().equals(existing.checkInDate())) {
                throw new InvalidReservationException("To shorten a paid stay, move the checkout date instead of the check-in date.");
            }

            // Nights already stayed aren't refunded this way; a guest leaving early is checked out.
            if (checkedIn && changes.checkOutDate().isBefore(LocalDate.now(clock))) {
                throw new InvalidReservationException("A checked-in guest's checkout can't be moved before today. "
                        + "If they're leaving early, check them out instead.");
            }

            if (approverUsername == null || approverUsername.isBlank()) {
                throw new ApprovalRequiredException("Shortening this stay needs a manager's approval. The removed nights are refunded.");
            }
        }

        StayQuote quote = quote(changes.checkInDate(), changes.checkOutDate(), changes.guestCount(), changes.roomTypeId(),
                changes.guestId());

        if (existing.roomId() != null) {
            boolean hasOverlap = reservationRepository.findOverlapping(existing.roomId(), changes.checkOutDate(), changes.checkInDate())
                                                      .stream()
                                                      .anyMatch(r -> r.id() != id);

            if (hasOverlap) {
                throw new DateConflictException();
            }
        } else {
            roomTypeRepository.findById(changes.roomTypeId())
                              .orElseThrow(RoomTypeNotFoundException::new);

            boolean available = roomTypeAvailabilityRepository.isAvailableForRange(
                    changes.roomTypeId(), changes.checkInDate(), changes.checkOutDate(), id);

            if (!available) {
                throw new RoomTypeUnavailableException();
            }
        }

        Reservation updated = new Reservation(id, existing.folioId(), changes.guestId(), existing.roomId(), changes.roomTypeId(),
                changes.checkInDate(), changes.checkOutDate(), existing.status(), existing.checkedInAt(), existing.checkedOutAt(),
                quote.tier(), changes.guestCount(), existing.channel(), existing.legalHold(), existing.createdAt(), LocalDateTime.now(),
                existing.confirmationCode(), changes.specialRequests());

        Reservation saved = reservationRepository.save(updated);
        Optional<Folio> repriced = stayCharges.repriceIfActive(saved);

        // Whatever the guest has now paid beyond the new total goes back to them, which needs a
        // manager. Asking (and checking the PIN) after the save is safe: refusing throws, and the
        // transaction undoes the save. One approval covers the whole edit.
        Folio folio = null;
        BigDecimal refund = BigDecimal.ZERO;

        if (paid) {
            folio = repriced.orElseGet(() -> folioRepository.findById(existing.folioId()).orElseThrow(FolioNotFoundException::new));
            refund = paymentService.overpayment(folio);
        }

        boolean needsManager = shorteningNeedsManager || refund.signum() > 0;

        if (needsManager && (approverUsername == null || approverUsername.isBlank())) {
            throw new ApprovalRequiredException("This change lowers what the guest paid, so it needs a manager's approval. "
                    + "The difference is refunded.");
        }

        Integer approvalId = null;

        if (needsManager) {
            ManagerApprovalService.ManagerApproval approval = managerApprovalService.approve(requesterEmployeeId, approverUsername,
                    approverPin);

            ManagerApprovalRecord approvalRecord = managerApprovalService.record(approval, requesterEmployeeId,
                    shorteningNeedsManager ? ManagerApprovalRecord.SHORTEN_STAY : ManagerApprovalRecord.LOWER_STAY_TOTAL,
                    id, existing.folioId(), refund, describeEdit(existing, saved));
            approvalId = approvalRecord == null ? null : approvalRecord.id();

            // Last, because money sent back to the card can't be undone: if anything above had
            // failed, the whole edit rolls back and no refund is sent.
            if (refund.signum() > 0) {
                paymentService.refund(folio, refund);
            }
        }

        auditService.record(AuditEvent.reservation(AuditAction.EDITED, saved)
                                      .withAmount(refund.signum() > 0 ? refund : null)
                                      .withApproval(approvalId)
                                      .withDetail("changes", describeEdit(existing, saved)));

        return saved;
    }

    private static String describeEdit(Reservation before, Reservation after) {
        List<String> changes = new ArrayList<>();

        if (before.guestCount() != after.guestCount()) {
            changes.add("guests " + before.guestCount() + " -> " + after.guestCount());
        }
        if (!Objects.equals(before.roomTypeId(), after.roomTypeId())) {
            changes.add("room type " + before.roomTypeId() + " -> " + after.roomTypeId());
        }
        if (!before.checkInDate().equals(after.checkInDate()) || !before.checkOutDate().equals(after.checkOutDate())) {
            changes.add("dates " + before.checkInDate() + "/" + before.checkOutDate() + " -> " + after.checkInDate() + "/" + after.checkOutDate());
        }
        if (!Objects.equals(before.guestId(), after.guestId())) {
            changes.add("guest changed");
        }

        return String.join("; ", changes);
    }

    @Transactional
    public void deleteReservation(int id) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        auditService.record(AuditEvent.reservation(AuditAction.DELETED, reservation));

        reservationRepository.deleteById(id);
    }

    public List<Room> getAvailableRoomsForCheckIn(int id) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        return roomRepository.findAvailableOfType(reservation.roomTypeId(), reservation.checkOutDate(), reservation.checkInDate(), id)
                             .stream()
                             .sorted(Comparator.comparingInt(Room::roomNumber))
                             .toList();
    }

    @Transactional
    public Reservation payFullStayNow(int id, PaymentSource payment) {
        Reservation reservation = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);

        if (!reservation.channel().equals(Reservation.Channel.WALK_IN)
                || !reservation.status().equals(Reservation.ReservationStatus.CONFIRMED)) {
            throw new InvalidReservationException();
        }

        Folio current = folioRepository.findById(reservation.folioId()).orElseThrow(FolioNotFoundException::new);

        // Already paid: refuse before changing anything.
        if (paymentService.balanceDue(current).signum() <= 0) {
            throw new StayAlreadySettledException();
        }

        PaymentSourceResolver.ResolvedPayment resolved = paymentSourceResolver.resolve(payment);
        Folio folio = stayCharges.reprice(reservation);
        BigDecimal due = paymentService.balanceDue(folio);

        if (due.signum() <= 0) {
            throw new StayAlreadySettledException();
        }

        paymentService.chargeFullStay(folio, due, resolved.providerName(), resolved.token(), resolveGuestEmail(reservation.guestId()));
        auditService.record(AuditEvent.reservation(AuditAction.CHARGED, reservation).withAmount(due).withDetail("for", "pay full stay now"));

        return reservation;
    }

    public CheckInEstimateResponse estimateCheckInCharge(int id) {
        Reservation reservation = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
        Folio folio = folioRepository.getFolioByReservationId(reservation.id()).orElseThrow(FolioNotFoundException::new);

        BigDecimal due = paymentService.balanceDue(folio);

        // What check-in will charge for the room: the balance still owed, if any.
        return new CheckInEstimateResponse(due, due.signum() > 0);
    }

    /**
     * Enters a guest who checked in on paper and is still staying (checked in on or before today,
     * leaving after today), so the system matches reality. The stay is checked in to the room,
     * its nights are posted, and the folio carries the price charged on paper if one is given.
     * Payment is recorded as made outside the system: in full, in part (the rest is collected
     * later with Settle Stay), or not yet. No card is charged, and no door code or message is
     * sent; the guest already has their key.
     */
    @Transactional
    public Reservation recordPaperStay(PaperStayRequest request) {
        LocalDate today = LocalDate.now(clock);

        if (!request.checkOutDate().isAfter(request.checkInDate())) {
            throw new InvalidReservationException("Check-out must be after check-in.");
        }

        if (request.checkInDate().isAfter(today) || !request.checkOutDate().isAfter(today)) {
            throw new InvalidReservationException("Only a guest who's still staying can be entered here: checked in on or before today, "
                    + "checking out after today. Book a future stay the usual way.");
        }

        guestRepository.findById(request.guestId()).orElseThrow(GuestNotFoundException::new);
        Room room = roomRepository.findById(request.roomId()).orElseThrow(RoomNotFoundException::new);

        if (room.status() == Room.RoomStatus.MAINTENANCE) {
            throw new NoRoomAvailableException("Room " + room.roomNumber() + " is marked for maintenance.");
        }

        if (!reservationRepository.findOverlapping(room.id(), request.checkOutDate(), request.checkInDate()).isEmpty()) {
            throw new NoRoomAvailableException("Room " + room.roomNumber() + " already has a stay on those dates.");
        }

        StayQuote quote = quote(request.checkInDate(), request.checkOutDate(), request.guestCount(), room.roomTypeId(),
                request.guestId());
        LocalDateTime now = LocalDateTime.now();

        Folio folio = folioRepository.save(new Folio(0, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, now, now));

        Reservation saved = reservationRepository.save(new Reservation(0, folio.id(), request.guestId(), room.id(), room.roomTypeId(),
                request.checkInDate(), request.checkOutDate(), Reservation.ReservationStatus.CHECKED_IN,
                request.checkInDate().atTime(STANDARD_CHECK_IN_HOUR, 0), null, quote.tier(), request.guestCount(),
                Reservation.Channel.WALK_IN, false, now, now, generateUniqueConfirmationCode(), null));

        folio = stayCharges.reprice(saved);

        if (request.paperTotal() != null) {
            folio = stayCharges.setStayTotal(saved, request.paperTotal());
        }

        BigDecimal paidOnPaper = switch (request.payment()) {
            case PAID_IN_FULL -> folio.total();
            case PARTIAL -> request.amountPaid();
            case UNPAID -> BigDecimal.ZERO;
        };

        if (paidOnPaper.compareTo(folio.total()) > 0) {
            throw new InvalidReservationException("The amount paid is more than the stay's total.");
        }

        if (paidOnPaper.signum() > 0) {
            paymentService.recordPaymentOutsideSystem(folio, saved.id(), paidOnPaper);
        }

        auditService.record(AuditEvent.reservation(AuditAction.PAPER_STAY_ENTERED, saved)
                                      .withAmount(paidOnPaper)
                                      .withDetail("stayTotal", folio.total())
                                      .withDetail("systemPrice", quote.total())
                                      .withDetail("payment", request.payment().name()));

        return saved;
    }

    @Transactional
    public Reservation setLegalHold(int id) {
        reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
        reservationRepository.setLegalHold(id);
        Reservation held = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
        auditService.record(AuditEvent.reservation(AuditAction.LEGAL_HOLD_SET, held));
        return held;
    }

    @Transactional
    public Reservation clearLegalHold(int id) {
        reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
        reservationRepository.clearLegalHold(id);
        Reservation released = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
        auditService.record(AuditEvent.reservation(AuditAction.LEGAL_HOLD_CLEARED, released));
        return released;
    }

    private record ReservationDraftResult(Reservation reservation, Folio folio, BigDecimal estimatedStayAmount) {
    }
}
