package com.staydesk.reservation;

import com.staydesk.audit.AuditAction;
import com.staydesk.audit.AuditEvent;
import com.staydesk.audit.AuditService;
import com.staydesk.exception.AlreadyCheckedInException;
import com.staydesk.exception.AlreadyCheckedOutException;
import com.staydesk.exception.CannotCancelException;
import com.staydesk.exception.DateConflictException;
import com.staydesk.exception.FolioNotFoundException;
import com.staydesk.exception.InvalidReservationException;
import com.staydesk.exception.NoReusableCredentialException;
import com.staydesk.exception.NoRoomAvailableException;
import com.staydesk.exception.ReservationNotFoundException;
import com.staydesk.exception.RoomTypeNotFoundException;
import com.staydesk.exception.RoomTypeUnavailableException;
import com.staydesk.model.EncryptedString;
import com.staydesk.model.Folio;
import com.staydesk.model.Guest;
import com.staydesk.model.ManagerApprovalRecord;
import com.staydesk.model.Rate;
import com.staydesk.model.Reservation;
import com.staydesk.model.ReusablePaymentCredential;
import com.staydesk.model.Room;
import com.staydesk.model.RoomType;
import com.staydesk.model.dto.CheckInResult;
import com.staydesk.model.dto.ExtendStayResult;
import com.staydesk.model.dto.ReservationEstimateResponse;
import com.staydesk.model.dto.ShortenStayResult;
import com.staydesk.payment.PaymentSource;
import com.staydesk.payment.PaymentSourceResolver;
import com.staydesk.provider.ProviderFactory;
import com.staydesk.repository.FolioRepository;
import com.staydesk.repository.GuestRepository;
import com.staydesk.repository.ReservationRepository;
import com.staydesk.repository.ReusablePaymentCredentialRepository;
import com.staydesk.repository.RoomRepository;
import com.staydesk.repository.RoomTypeAvailabilityRepository;
import com.staydesk.repository.RoomTypeRepository;
import com.staydesk.reservation.pricing.StayPricing;
import com.staydesk.reservation.pricing.StayQuote;
import com.staydesk.reservation.pricing.StayRequest;
import com.staydesk.service.EmailService;
import com.staydesk.service.HousekeepingService;
import com.staydesk.service.LockPasscodeService;
import com.staydesk.service.ManagerApprovalService;
import com.staydesk.service.PaymentCredentialService;
import com.staydesk.service.PaymentService;
import com.staydesk.service.PropertySettingsService;
import com.staydesk.service.SmsService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every change to a reservation's status: check-in, checkout, cancellation, no-show, and the
 * extend/shorten actions on a stay that's under way. Each is one guarded method. Moved out of
 * ReservationService unchanged (#501); the refund policy lives here.
 */
@Service
public class ReservationLifecycle {

    private final ReservationRepository reservationRepository;
    private final RoomRepository roomRepository;
    private final RoomTypeRepository roomTypeRepository;
    private final RoomTypeAvailabilityRepository roomTypeAvailabilityRepository;
    private final FolioRepository folioRepository;
    private final StayPricing stayPricing;
    private final StayCharges stayCharges;
    private final PaymentService paymentService;
    private final GuestRepository guestRepository;
    private final SmsService smsService;
    private final EmailService emailService;
    private final LockPasscodeService lockPasscodeService;
    private final PaymentSourceResolver paymentSourceResolver;
    private final PaymentCredentialService paymentCredentialService;
    private final ReusablePaymentCredentialRepository reusablePaymentCredentialRepository;
    private final HousekeepingService housekeepingService;
    private final PropertySettingsService propertySettingsService;
    private final ManagerApprovalService managerApprovalService;
    private final Clock clock;
    private final AuditService auditService;

    public ReservationLifecycle(ReservationRepository reservationRepository, RoomRepository roomRepository,
                                RoomTypeRepository roomTypeRepository, RoomTypeAvailabilityRepository roomTypeAvailabilityRepository,
                                FolioRepository folioRepository, StayPricing stayPricing, StayCharges stayCharges,
                                PaymentService paymentService, GuestRepository guestRepository, SmsService smsService,
                                EmailService emailService, LockPasscodeService lockPasscodeService,
                                PaymentSourceResolver paymentSourceResolver, PaymentCredentialService paymentCredentialService,
                                ReusablePaymentCredentialRepository reusablePaymentCredentialRepository,
                                HousekeepingService housekeepingService, PropertySettingsService propertySettingsService,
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
        this.guestRepository = guestRepository;
        this.smsService = smsService;
        this.emailService = emailService;
        this.lockPasscodeService = lockPasscodeService;
        this.paymentSourceResolver = paymentSourceResolver;
        this.paymentCredentialService = paymentCredentialService;
        this.reusablePaymentCredentialRepository = reusablePaymentCredentialRepository;
        this.housekeepingService = housekeepingService;
        this.propertySettingsService = propertySettingsService;
        this.managerApprovalService = managerApprovalService;
        this.clock = clock;
        this.auditService = auditService;
    }

    static final String CANCELLATION_WINDOW_SETTING = "cancellation_window_days";

    static final int DEFAULT_CANCELLATION_WINDOW_DAYS = 2;


    /**
     * Checks a guest in: assigns the room, reprices the stay, charges the room if it isn't paid
     * yet, and places the incidentals hold. {@code roomPayment} may be null when the room is
     * already paid (online and remote check-in bookings); it's required otherwise.
     */
    @Transactional
    public CheckInResult checkIn(int id, int roomId, PaymentSource incidentalsPayment, PaymentSource roomPayment) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        if (reservation.status().equals(Reservation.ReservationStatus.CHECKED_IN)) {
            throw new AlreadyCheckedInException();
        } else if (!reservation.status().equals(Reservation.ReservationStatus.CONFIRMED)) {
            throw new InvalidReservationException();
        }

        // Resolve both payments before changing anything, so an unknown terminal fails cleanly.
        PaymentSourceResolver.ResolvedPayment incidentals = paymentSourceResolver.resolve(incidentalsPayment);
        PaymentSourceResolver.ResolvedPayment roomCharge = roomPayment == null ? null : paymentSourceResolver.resolve(roomPayment);

        Folio current = folioRepository.findById(reservation.folioId()).orElseThrow(FolioNotFoundException::new);

        // Without a room payment, the stay must already be paid for.
        if (roomCharge == null && paymentService.balanceDue(current).signum() > 0) {
            throw new InvalidReservationException();
        }

        Room room = roomRepository.findAvailableOfType(reservation.roomTypeId(), reservation.checkOutDate(), reservation.checkInDate(), id)
                                  .stream()
                                  .filter(r -> r.id() == roomId)
                                  .findFirst()
                                  .orElseThrow(NoRoomAvailableException::new);

        reservationRepository.assignRoom(id, room.id());
        reservationRepository.updateReservationStatusToCheckedIn(id);

        // Reprice at check-in so an override created since booking is reflected before the card is charged.
        Folio folio = stayCharges.reprice(reservation);

        // Charge whatever's still owed (a guest may have paid part of the stay already).
        BigDecimal due = paymentService.balanceDue(folio);

        if (roomCharge != null && due.signum() > 0) {
            paymentService.chargeFullStay(folio, due, roomCharge.providerName(), roomCharge.token(),
                    resolveGuestEmail(reservation.guestId()));
        }

        paymentService.createIncidentalHold(folio, id, incidentals.providerName(), incidentals.token(),
                resolveGuestEmail(reservation.guestId()));

        Reservation checkedIn = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);

        auditService.record(AuditEvent.reservation(AuditAction.CHECKED_IN, checkedIn)
                                      .withAmount(roomCharge != null && due.signum() > 0 ? due : null)
                                      .withDetail("roomId", room.id()));

        LockPasscodeService.PasscodeResult passcodeResult = lockPasscodeService.issuePasscode(checkedIn, room);

        if (passcodeResult.outcome() == LockPasscodeService.PasscodeResult.Outcome.ISSUED && checkedIn.guestId() != null) {
            guestRepository.findById(checkedIn.guestId()).ifPresent(guest -> {
                if (guest.smsConsent()) {
                    smsService.sendCheckInComplete(guest, room.roomNumber(), passcodeResult.passcode());
                }

                emailService.sendCheckInComplete(guest, room.roomNumber(), passcodeResult.passcode());
            });
        }

        return new CheckInResult(checkedIn, passcodeResult.outcome());
    }

    @Transactional
    public Reservation checkOut(int id) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        LocalDateTime now = LocalDateTime.now();

        if (reservation.status().equals(Reservation.ReservationStatus.CHECKED_OUT)) {
            throw new AlreadyCheckedOutException();
        } else if (!reservation.status().equals(Reservation.ReservationStatus.CHECKED_IN)) {
            throw new InvalidReservationException();
        }

        reservationRepository.updateReservationStatusToCheckedOut(id);

        if (reservation.roomId() != null) {
            housekeepingService.markDirty(reservation.roomId());
        }

        lockPasscodeService.revokePasscodes(id);

        // Leaving before the checkout date: the unused nights become non-refundable and the stay's
        // dates record when the guest actually left.
        long bookedNights = ChronoUnit.DAYS.between(reservation.checkInDate(), reservation.checkOutDate());
        long nightsUsed = Math.max(1, ChronoUnit.DAYS.between(reservation.checkInDate(), LocalDate.now(clock)));

        Folio folio;

        if (nightsUsed < bookedNights) {
            folio = stayCharges.departEarly(reservation, (int) nightsUsed);
            reservationRepository.updateCheckOutDate(id, reservation.checkInDate().plusDays(nightsUsed));
        } else {
            folio = stayCharges.reprice(reservation);
        }

        boolean isLastActiveReservation = !reservationRepository.existsOtherActiveByFolioId(reservation.folioId(), id);

        if (isLastActiveReservation) {
            Folio closedFolio = folioRepository.save(new Folio(folio.id(), Folio.FolioStatus.CLOSED,
                    folio.total(), folio.paidAt(), folio.createdAt(), now));

            if (!paymentService.requiresManualCapture(closedFolio)) {
                paymentService.capture(closedFolio);
                folioRepository.save(new Folio(closedFolio.id(), closedFolio.status(),
                        closedFolio.total(), LocalDateTime.now(), closedFolio.createdAt(), LocalDateTime.now()));
            }

            paymentService.closeRecordOnlyHolds(closedFolio);
            paymentCredentialService.scheduleExpiry(folio.id(), now.plusDays(30));
        }

        auditService.record(AuditEvent.reservation(AuditAction.CHECKED_OUT, reservation)
                                      .withDetail("leftEarly", nightsUsed < bookedNights));

        return reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
    }

    private record ExtendStayContext(Reservation reservation, Reservation extended, Folio folio, BigDecimal chargeAmount,
                                     LocalDateTime now) {
    }

    private void validateExtendStay(Reservation reservation, LocalDate newCheckOutDate) {
        if (!reservation.status().equals(Reservation.ReservationStatus.CHECKED_IN)) {
            throw new InvalidReservationException();
        }

        if (!newCheckOutDate.isAfter(reservation.checkOutDate())) {
            throw new InvalidReservationException();
        }
    }

    public ReservationEstimateResponse estimateExtendStayCharge(int id, LocalDate newCheckOutDate) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        validateExtendStay(reservation, newCheckOutDate);

        BigDecimal charge = extensionCharge(reservation, withCheckOutDate(reservation, newCheckOutDate));

        return new ReservationEstimateResponse(charge, BigDecimal.ZERO, charge);
    }

    /**
     * What extending a stay costs: the difference between the two stays' quotes (which picks up a
     * tier change across the whole stay, e.g. 4 nights becoming 7) plus per-night extras for the
     * added nights. The estimate and the actual charge both use this, so they can't disagree.
     */
    private BigDecimal extensionCharge(Reservation reservation, Reservation extended) {
        BigDecimal roomDifference = quote(extended).total().subtract(quote(reservation).total());
        long addedNights = ChronoUnit.DAYS.between(reservation.checkOutDate(), extended.checkOutDate());
        BigDecimal extras = stayCharges.perNightExtrasPerNight(reservation).multiply(BigDecimal.valueOf(addedNights));

        return roomDifference.add(extras);
    }

    private Reservation withCheckOutDate(Reservation r, LocalDate newCheckOutDate) {
        Rate.RateType tier = quote(r.checkInDate(), newCheckOutDate, r.guestCount(), r.roomTypeId(), r.guestId()).tier();

        return new Reservation(r.id(), r.folioId(), r.guestId(), r.roomId(), r.roomTypeId(), r.checkInDate(), newCheckOutDate,
                r.status(), r.checkedInAt(), r.checkedOutAt(), tier, r.guestCount(), r.channel(), r.legalHold(), r.createdAt(),
                LocalDateTime.now(), r.confirmationCode(), r.specialRequests());
    }

    private ExtendStayContext prepareExtendStay(int id, LocalDate newCheckOutDate) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        validateExtendStay(reservation, newCheckOutDate);

        boolean hasConflict = reservationRepository.findOverlapping(reservation.roomId(), newCheckOutDate, reservation.checkOutDate())
                                                    .stream()
                                                    .anyMatch(r -> r.id() != id);

        if (hasConflict) {
            throw new DateConflictException();
        }

        boolean isRegularGuest = reservation.guestId() != null && guestRepository.findById(reservation.guestId())
                                                                                  .map(Guest::regularGuest)
                                                                                  .orElse(false);

        // findOverlapping above only catches a conflict against a room already assigned to another
        // reservation. A not-yet-checked-in reservation for the same room type has room_id = NULL
        // (deferred room assignment) until its own check-in, so it's invisible to that check -
        // extending into its dates would otherwise go through with nothing stopping it. Regular
        // Guests are exempted: a long-term guest already in the room takes priority over a newer,
        // not-yet-arrived reservation for the same room type.
        if (!isRegularGuest) {
            RoomType roomType = roomTypeRepository.findById(reservation.roomTypeId())
                                                  .orElseThrow(RoomTypeNotFoundException::new);

            boolean available = roomTypeAvailabilityRepository.isAvailableForRange(
                    roomType.id(), reservation.checkOutDate(), newCheckOutDate, id);

            if (!available) {
                throw new RoomTypeUnavailableException();
            }
        }

        Reservation extended = withCheckOutDate(reservation, newCheckOutDate);
        BigDecimal chargeAmount = extensionCharge(reservation, extended);
        Folio folio = stayCharges.reprice(extended);

        return new ExtendStayContext(reservation, extended, folio, chargeAmount, LocalDateTime.now());
    }

    /**
     * Corrects a stay that was booked for too long by mistake. Needs a manager's username and PIN.
     * The stay is repriced to the new checkout date and, if the room was paid, the difference (the
     * removed room nights plus their per-night extras) is refunded. This is the one place the
     * no-refund policy is overridden, so every use is recorded with the approving manager.
     */
    @Transactional
    public ShortenStayResult shortenStay(int id, LocalDate newCheckOutDate, UUID requesterEmployeeId, String approverUsername,
                                         String approverPin) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        if (reservation.status() != Reservation.ReservationStatus.CONFIRMED
                && reservation.status() != Reservation.ReservationStatus.CHECKED_IN) {
            throw new InvalidReservationException();
        }

        boolean validDate = newCheckOutDate.isBefore(reservation.checkOutDate()) && newCheckOutDate.isAfter(reservation.checkInDate());
        boolean pastForGuestInHouse = reservation.status() == Reservation.ReservationStatus.CHECKED_IN
                && newCheckOutDate.isBefore(LocalDate.now(clock));

        if (!validDate || pastForGuestInHouse) {
            throw new InvalidReservationException();
        }

        ManagerApprovalService.ManagerApproval approval = managerApprovalService.approve(requesterEmployeeId, approverUsername, approverPin);

        Reservation shortened = withCheckOutDate(reservation, newCheckOutDate);

        Folio folio = stayCharges.reprice(shortened);
        Reservation saved = reservationRepository.save(shortened);

        // Whatever the guest has now paid beyond the shorter stay goes back to them.
        BigDecimal refund = paymentService.overpayment(folio);

        ManagerApprovalRecord approvalRecord = managerApprovalService.record(approval, requesterEmployeeId, ManagerApprovalRecord.SHORTEN_STAY, id, folio.id(), refund,
                "Checkout " + reservation.checkOutDate() + " -> " + newCheckOutDate);

        // Last, because money sent back to the card can't be undone: if anything above had
        // failed, the whole change rolls back and no refund is sent.
        if (refund.signum() > 0) {
            paymentService.refund(folio, refund);
        }

        auditService.record(AuditEvent.reservation(AuditAction.SHORTENED, saved)
                                      .withAmount(refund)
                                      .withApproval(approvalRecord == null ? null : approvalRecord.id())
                                      .withDetail("checkOutDate", reservation.checkOutDate() + " -> " + newCheckOutDate));

        return new ShortenStayResult(saved, refund);
    }

    private Reservation saveExtendedReservation(ExtendStayContext ctx) {
        return reservationRepository.save(ctx.extended());
    }

    /**
     * Extends a checked-in stay and charges the difference: to the card saved at check-in, or a
     * card run on the terminal. A newly entered online card isn't accepted here.
     */
    @Transactional
    public ExtendStayResult extendStay(int id, LocalDate newCheckOutDate, PaymentSource payment) {
        if (payment instanceof PaymentSource.Card) {
            throw new InvalidReservationException();
        }

        PaymentSourceResolver.ResolvedPayment terminal = payment instanceof PaymentSource.Terminal
                ? paymentSourceResolver.resolve(payment)
                : null;

        ExtendStayContext ctx = prepareExtendStay(id, newCheckOutDate);
        String description = "Stay extension to " + newCheckOutDate;
        String email = resolveGuestEmail(ctx.reservation().guestId());

        if (terminal != null) {
            paymentService.chargeCardPresent(ctx.folio(), ctx.chargeAmount(), terminal.providerName(), terminal.token(), description, email);
        } else {
            ReusablePaymentCredential credential = reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(ctx.folio().id())
                    .stream()
                    .filter(c -> c.expiresAt() == null || c.expiresAt().isAfter(ctx.now()))
                    .filter(c -> !ProviderFactory.CARD_PRESENT_RECORD_ONLY_PROVIDER.equals(c.provider()))
                    .findFirst()
                    .orElseThrow(NoReusableCredentialException::new);

            paymentService.chargeStoredCredential(ctx.folio(), credential, ctx.chargeAmount(), description, email);
        }

        Reservation saved = saveExtendedReservation(ctx);

        auditService.record(AuditEvent.reservation(AuditAction.EXTENDED, saved)
                                      .withAmount(ctx.chargeAmount())
                                      .withDetail("checkOutDate", ctx.reservation().checkOutDate() + " -> " + newCheckOutDate));

        return new ExtendStayResult(saved, ctx.chargeAmount());
    }

    /**
     * Cancels a reservation that hasn't checked in, applying the cancellation policy:
     * <ul>
     *     <li>Paid, cancelled at least {@code cancellation_window_days} before check-in: the nights
     *     come off the folio and whatever was paid beyond what's left on it is refunded.</li>
     *     <li>Paid, cancelled inside the window: the guest forfeits the first night, which stays on
     *     the folio; whatever was paid beyond that is refunded.</li>
     *     <li>Not paid yet: the nights come off the folio and nothing is charged.</li>
     * </ul>
     * When it's the folio's last active reservation, open holds are released and the folio closes.
     */
    @Transactional
    public Reservation cancelReservation(int id) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        if (reservation.status() != Reservation.ReservationStatus.CONFIRMED) {
            throw new CannotCancelException();
        }

        // A reservation with no folio (bad data) still gets its status changed.
        boolean lateCancellation = insideCancellationWindow(reservation);
        BigDecimal refunded = folioRepository.findById(reservation.folioId()).map(folio -> {
            if (lateCancellation) {
                return applyFirstNightForfeit(reservation, folio);
            }

            boolean paid = paymentService.hasPaid(folio.id());
            Folio remaining = stayCharges.removeStay(reservation);
            BigDecimal back = paid ? paymentService.refundOverpayment(remaining) : null;

            closeIfLastActive(reservation, remaining, paid);
            return back;
        }).orElse(null);

        auditService.record(AuditEvent.reservation(AuditAction.CANCELLED, reservation)
                                      .withAmount(refunded)
                                      .withDetail("forfeitedFirstNight", lateCancellation));

        return saveWithStatus(reservation, Reservation.ReservationStatus.CANCELLED);
    }

    /** A no-show forfeits the first night, same as a late cancellation. */
    @Transactional
    public Reservation markNoShow(int id) {
        Reservation reservation = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);

        if (!reservation.status().equals(Reservation.ReservationStatus.CONFIRMED)) {
            throw new InvalidReservationException();
        }

        BigDecimal refunded = folioRepository.findById(reservation.folioId())
                                             .map(folio -> applyFirstNightForfeit(reservation, folio))
                                             .orElse(null);

        auditService.record(AuditEvent.reservation(AuditAction.NO_SHOW, reservation).withAmount(refunded));

        return saveWithStatus(reservation, Reservation.ReservationStatus.NO_SHOW);
    }

    /**
     * The late-cancellation and no-show outcome. If anything was paid, the first night stays on the
     * folio and whatever was paid beyond what's left is refunded. If nothing was collected, the
     * nights come off and nothing is charged (the motel's current choice; see #501). Returns what
     * was refunded, if anything.
     */
    private BigDecimal applyFirstNightForfeit(Reservation reservation, Folio folio) {
        boolean paid = paymentService.hasPaid(folio.id());
        Folio remaining;
        BigDecimal refunded = null;

        if (paid) {
            // The first night stays on the folio; anything paid beyond what's left is refunded.
            remaining = stayCharges.forfeitFirstNight(reservation);
            refunded = paymentService.refundOverpayment(remaining);
        } else {
            remaining = stayCharges.removeStay(reservation);
        }

        closeIfLastActive(reservation, remaining, paid);
        return refunded;
    }

    /**
     * Closes the folio once no other reservation on it is still active. A paid folio only has its
     * holds released, so collected money stays put; an unpaid one has everything voided, as before.
     */
    private void closeIfLastActive(Reservation reservation, Folio folio, boolean paid) {
        if (reservationRepository.existsOtherActiveByFolioId(reservation.folioId(), reservation.id())) {
            return;
        }

        if (paid) {
            paymentService.releaseHolds(folio);
        } else {
            paymentService.cancelOpenHolds(folio);
        }

        folioRepository.closeFolio(folio.id());
    }

    /**
     * Inside the window means fewer than {@code cancellation_window_days} calendar days from today
     * (the motel's date) to check-in. With a window of 2, cancelling on the 13th for the 15th is a
     * full refund; on the 14th it forfeits the first night.
     */
    private boolean insideCancellationWindow(Reservation reservation) {
        long daysUntilCheckIn = ChronoUnit.DAYS.between(LocalDate.now(clock), reservation.checkInDate());
        return daysUntilCheckIn < cancellationWindowDays();
    }

    private int cancellationWindowDays() {
        try {
            return Integer.parseInt(propertySettingsService.getProperty(CANCELLATION_WINDOW_SETTING).value().trim());
        } catch (RuntimeException e) {
            return DEFAULT_CANCELLATION_WINDOW_DAYS;
        }
    }

    private Reservation saveWithStatus(Reservation reservation, Reservation.ReservationStatus status) {
        return reservationRepository.save(new Reservation(reservation.id(), reservation.folioId(), reservation.guestId(), reservation.roomId(),
                reservation.roomTypeId(), reservation.checkInDate(), reservation.checkOutDate(), status, reservation.checkedInAt(),
                reservation.checkedOutAt(), reservation.rateType(), reservation.guestCount(), reservation.channel(), reservation.legalHold(),
                reservation.createdAt(), LocalDateTime.now(), reservation.confirmationCode(), reservation.specialRequests()));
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
}
