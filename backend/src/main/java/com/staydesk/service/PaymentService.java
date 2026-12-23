package com.staydesk.service;

import com.staydesk.exception.NoReusableCredentialException;
import com.staydesk.exception.PaymentDeclinedException;
import com.staydesk.model.Folio;
import com.staydesk.model.FolioPayment;
import com.staydesk.model.FolioPayment.PaymentKind;
import com.staydesk.model.FolioPayment.PaymentStatus;
import com.staydesk.model.ReusablePaymentCredential;
import com.staydesk.model.dto.BillingAddress;
import com.staydesk.payment.AuthResult;
import com.staydesk.payment.CaptureResult;
import com.staydesk.payment.PaymentProvider;
import com.staydesk.payment.RefundResult;
import com.staydesk.payment.VoidResult;
import com.staydesk.payment.PaymentSource;
import com.staydesk.payment.PaymentSourceResolver;
import com.staydesk.provider.ProviderFactory;
import com.staydesk.model.IncidentChargeRequest;
import com.staydesk.repository.FolioPaymentRepository;
import com.staydesk.repository.IncidentChargeRequestRepository;
import com.staydesk.repository.ReusablePaymentCredentialRepository;
import com.staydesk.repository.TerminalTransactionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class PaymentService {

    private static final Logger LOGGER = LoggerFactory.getLogger(PaymentService.class);

    private final ProviderFactory providerFactory;
    private final FolioPaymentRepository folioPaymentRepository;
    private final PropertySettingsService propertySettingsService;
    private final PaymentCredentialService paymentCredentialService;
    private final ReusablePaymentCredentialRepository reusablePaymentCredentialRepository;
    private final PaymentSourceResolver paymentSourceResolver;
    private final TerminalTransactionRepository terminalTransactionRepository;
    private final IncidentChargeRequestRepository incidentChargeRequestRepository;

    public PaymentService(ProviderFactory providerFactory,
                          FolioPaymentRepository folioPaymentRepository,
                          PropertySettingsService propertySettingsService,
                          PaymentCredentialService paymentCredentialService,
                          ReusablePaymentCredentialRepository reusablePaymentCredentialRepository,
                          PaymentSourceResolver paymentSourceResolver,
                          TerminalTransactionRepository terminalTransactionRepository,
                          IncidentChargeRequestRepository incidentChargeRequestRepository) {
        this.providerFactory = providerFactory;
        this.folioPaymentRepository = folioPaymentRepository;
        this.propertySettingsService = propertySettingsService;
        this.paymentCredentialService = paymentCredentialService;
        this.reusablePaymentCredentialRepository = reusablePaymentCredentialRepository;
        this.paymentSourceResolver = paymentSourceResolver;
        this.terminalTransactionRepository = terminalTransactionRepository;
        this.incidentChargeRequestRepository = incidentChargeRequestRepository;
    }

    /**
     * Backfills terminal_transactions.folio_payment_id for a brand-new hold/charge, where no
     * FolioPayment row existed yet when the provider call (and, for the Ingenico terminal, its
     * terminal_transactions row) was made - see {@link PaymentProvider#authorize} javadoc. A
     * harmless no-op for every other provider, since only the terminal bridge ever writes rows
     * into that table.
     */
    private void linkTerminalTransaction(String providerTransactionId, int folioPaymentId) {
        if (providerTransactionId == null) {
            return;
        }

        terminalTransactionRepository.linkToFolioPayment(providerTransactionId, folioPaymentId);
    }

    public void createIncidentalHold(Folio folio, int reservationId, String providerName,
                                     String incidentalsPaymentMethodId, String customerEmail) {
        LocalDateTime now = LocalDateTime.now();

        String holdAmountString = propertySettingsService.getProperty("incidentals_hold_amount").value();
        BigDecimal holdAmount = BigDecimal.ZERO;

        try {
            holdAmount = new BigDecimal(holdAmountString);
        } catch (NumberFormatException e) {
            LOGGER.error("Could not parse hold amount", e);
        }

        createHold(folio, reservationId, PaymentKind.INCIDENTALS, providerName, holdAmount, incidentalsPaymentMethodId, now, customerEmail);
    }

    /**
     * Retroactively captures a card on file for a CHECKED_IN reservation that never got one at
     * check-in (e.g. a guest entered from paper) - reuses the same incidentals-hold-to-credential
     * flow check-in already does, just triggered later instead of only at check-in time.
     */
    public void addCardOnFile(Folio folio, int reservationId, String paymentMethodId, String customerEmail) {
        createIncidentalHold(folio, reservationId, providerFactory.getPaymentProviderName(), paymentMethodId, customerEmail);
    }

    /**
     * Same as {@link #addCardOnFile}, but via a card-present terminal sale (or record-only
     * recording, matching every other terminal-or-record-only flow) instead of manual card entry.
     * A record-only "card on file" is deliberately excluded from future auto-charge lookups (see
     * {@link #chargeExtraToCardOnFile} and extendStay) since it was never a real card - it exists
     * here purely so this doesn't dead-end for a record-only checked-in guest, matching the
     * per-transaction terminal/record-only fallback available everywhere else.
     */
    public void addCardOnFileTerminal(Folio folio, int reservationId, Integer posDeviceId, String customerEmail) {
        PaymentSourceResolver.ResolvedPayment terminal = paymentSourceResolver.resolve(new PaymentSource.Terminal(posDeviceId));

        createIncidentalHold(folio, reservationId, terminal.providerName(), terminal.token(), customerEmail);
    }

    public void cancelOpenHolds(Folio folio) {
        folioPaymentRepository.findByFolioId(folio.id()).forEach(payment -> {
            if (payment.status() == PaymentStatus.REQUIRES_CAPTURE) {
                cancelHold(payment);
            } else if (payment.status() == PaymentStatus.CAPTURED || payment.status() == PaymentStatus.PARTIALLY_REFUNDED) {
                refundPayment(payment);
            }
        });
    }

    /**
     * Voids any authorization holds still open on the folio and leaves captured payments alone.
     * Unlike {@link #cancelOpenHolds}, it never refunds money already collected, so the refund
     * policy decides refunds and this only lets go of holds.
     */
    public void releaseHolds(Folio folio) {
        folioPaymentRepository.findByFolioId(folio.id()).stream()
                              .filter(payment -> payment.status() == PaymentStatus.REQUIRES_CAPTURE)
                              .forEach(this::cancelHold);
    }

    /**
     * Closes the incidentals entries that record-only check-in creates. They hold no money (the
     * card was run on a standalone terminal), and capture skips them, so without this they sat in
     * REQUIRES_CAPTURE forever. Never calls a provider.
     */
    public void closeRecordOnlyHolds(Folio folio) {
        LocalDateTime now = LocalDateTime.now();

        folioPaymentRepository.findByFolioId(folio.id()).stream()
                              .filter(payment -> payment.kind() == PaymentKind.INCIDENTALS)
                              .filter(payment -> payment.status() == PaymentStatus.REQUIRES_CAPTURE)
                              .filter(payment -> !isReal(payment))
                              .forEach(payment -> folioPaymentRepository.save(new FolioPayment(payment.id(), payment.folioId(),
                                      payment.reservationId(), payment.kind(), payment.provider(), payment.stripePaymentIntentId(),
                                      payment.cardLast4(), PaymentStatus.CANCELED, payment.authorizedAmount(), BigDecimal.ZERO, null,
                                      payment.createdAt(), now)));
    }

    private FolioPayment refundPayment(FolioPayment payment) {
        PaymentProvider provider = providerFactory.getProvider(payment.provider());

        VoidResult voidResult = provider.void_(payment.stripePaymentIntentId(), payment.id());

        if (!voidResult.success()) {
            RefundResult refundResult = provider.refund(payment.stripePaymentIntentId(), payment.capturedAmount(), payment.cardLast4(),
                    payment.id());

            if (!refundResult.success()) {
                folioPaymentRepository.save(new FolioPayment(payment.id(), payment.folioId(), payment.reservationId(), payment.kind(),
                        payment.provider(), payment.stripePaymentIntentId(), payment.cardLast4(), PaymentStatus.FAILED,
                        payment.authorizedAmount(), payment.capturedAmount(), refundResult.message(), payment.createdAt(), LocalDateTime.now()));
                throw new RuntimeException("Failed to void or refund " + payment.kind() + " payment " + payment.stripePaymentIntentId()
                                           + ": " + refundResult.message());
            }
        }

        return folioPaymentRepository.save(new FolioPayment(payment.id(), payment.folioId(), payment.reservationId(), payment.kind(),
                payment.provider(), payment.stripePaymentIntentId(), payment.cardLast4(), PaymentStatus.CANCELED,
                payment.authorizedAmount(), payment.capturedAmount(), null, payment.createdAt(), LocalDateTime.now()));
    }

    private void createHold(Folio folio, int reservationId, PaymentKind kind, String providerName, BigDecimal amount,
                            String paymentMethodId, LocalDateTime now, String customerEmail) {
        // No FolioPayment row exists yet, so the provider call can't be given a folio_payment_id -
        // linkTerminalTransaction backfills it below once the row is saved.
        AuthResult result = providerFactory.getProvider(providerName)
                                           .authorize(amount, paymentMethodId, kind + " hold for folio " + folio.id(), customerEmail, null);

        if (!result.success()) {
            throw new PaymentDeclinedException("Failed to create " + kind + " hold for folio " + folio.id() + ": " + result.message());
        }

        FolioPayment saved = folioPaymentRepository.save(new FolioPayment(0, folio.id(), reservationId, kind, providerName, result.transactionId(),
                result.cardLast4(), PaymentStatus.REQUIRES_CAPTURE, amount, null, null, now, now));
        linkTerminalTransaction(result.transactionId(), saved.id());

        if (kind == PaymentKind.INCIDENTALS) {
            paymentCredentialService.captureCheckInCredential(folio, reservationId, providerName, saved);
        }
    }

    /**
     * Settles a folio at checkout. What the guest still owes ({@link #balanceDue}) is taken from
     * uncaptured holds made through a real provider: room holds first, then incidentals. Holds
     * not needed are released. Money already paid counts first, so a stay extension or extra
     * charged after check-in isn't collected a second time.
     */
    public PaymentCaptureResult capture(Folio folio) {
        List<FolioPayment> payments = folioPaymentRepository.findByFolioId(folio.id());

        if (collectedOutsideTheApp(payments)) {
            return new PaymentCaptureResult(null, List.of(), BigDecimal.ZERO);
        }

        BigDecimal remaining = balanceDue(folio);

        FolioPayment room = null;

        for (FolioPayment hold : realHolds(payments, PaymentKind.ROOM)) {
            if (remaining.signum() > 0) {
                BigDecimal amount = remaining.min(hold.authorizedAmount());
                room = captureHold(hold, amount);
                remaining = remaining.subtract(amount);
            } else {
                room = cancelHold(hold);
            }
        }

        if (room == null) {
            room = stayPayments(folio.id()).stream()
                                           .filter(p -> p.kind() == PaymentKind.ROOM)
                                           .findFirst()
                                           .orElse(null);
        }

        List<FolioPayment> settledIncidentals = new ArrayList<>();

        for (FolioPayment hold : realHolds(payments, PaymentKind.INCIDENTALS)) {
            if (remaining.signum() > 0) {
                BigDecimal amount = remaining.min(hold.authorizedAmount());
                settledIncidentals.add(captureHold(hold, amount));
                remaining = remaining.subtract(amount);
            } else {
                settledIncidentals.add(cancelHold(hold));
            }
        }

        return new PaymentCaptureResult(room, settledIncidentals, remaining);
    }

    public record CapturePreview(BigDecimal amount) {
    }

    /**
     * What checkout would take from the incidentals hold: the balance still owed after any room
     * hold. Zero when nothing more is owed, and also when nothing on the folio went through a real
     * provider (everything was recorded under the record-only stand-in or paid outside the
     * system), since that money is collected out-of-band and there's nothing for the app to do.
     */
    public CapturePreview previewCapture(Folio folio) {
        List<FolioPayment> payments = folioPaymentRepository.findByFolioId(folio.id());

        if (collectedOutsideTheApp(payments)) {
            return new CapturePreview(BigDecimal.ZERO);
        }

        List<FolioPayment> roomHolds = realHolds(payments, PaymentKind.ROOM);

        BigDecimal coveredByRoomHolds = roomHolds.stream().map(FolioPayment::authorizedAmount).reduce(BigDecimal.ZERO, BigDecimal::add);

        return new CapturePreview(balanceDue(folio).subtract(coveredByRoomHolds).max(BigDecimal.ZERO));
    }

    /**
     * Whether checkout should prompt staff for any action before the folio is considered paid:
     * true when something beyond the room hold would come off the incidentals hold.
     */
    public boolean requiresManualCapture(Folio folio) {
        return previewCapture(folio).amount().compareTo(BigDecimal.ZERO) > 0;
    }

    /** A payment made through a provider that can actually capture, void or refund money. */
    private static boolean isReal(FolioPayment payment) {
        return !ProviderFactory.CARD_PRESENT_RECORD_ONLY_PROVIDER.equals(payment.provider())
               && !ProviderFactory.PAID_OUTSIDE_SYSTEM_PROVIDER.equals(payment.provider());
    }

    /** Nothing on the folio went through a real provider: it's all being settled out-of-band. */
    private static boolean collectedOutsideTheApp(List<FolioPayment> payments) {
        return payments.stream().noneMatch(PaymentService::isReal);
    }

    private static List<FolioPayment> realHolds(List<FolioPayment> payments, PaymentKind kind) {
        return payments.stream()
                       .filter(p -> p.kind() == kind)
                       .filter(p -> p.status() == PaymentStatus.REQUIRES_CAPTURE)
                       .filter(PaymentService::isReal)
                       .toList();
    }

    private FolioPayment captureHold(FolioPayment hold, BigDecimal amount) {
        CaptureResult result = providerFactory.getProvider(hold.provider()).capture(hold.stripePaymentIntentId(), amount, hold.id());

        if (!result.success()) {
            folioPaymentRepository.save(new FolioPayment(hold.id(), hold.folioId(), hold.reservationId(), hold.kind(),
                    hold.provider(), hold.stripePaymentIntentId(), hold.cardLast4(), PaymentStatus.FAILED,
                    hold.authorizedAmount(), hold.capturedAmount(), result.message(), hold.createdAt(), LocalDateTime.now()));
            throw new RuntimeException("Failed to capture " + hold.kind() + " hold " + hold.stripePaymentIntentId()
                                       + ": " + result.message());
        }

        return folioPaymentRepository.save(new FolioPayment(hold.id(), hold.folioId(), hold.reservationId(), hold.kind(),
                hold.provider(), hold.stripePaymentIntentId(), hold.cardLast4(), PaymentStatus.CAPTURED, hold.authorizedAmount(), amount,
                null, hold.createdAt(), LocalDateTime.now()));
    }

    private FolioPayment cancelHold(FolioPayment hold) {
        VoidResult result = providerFactory.getProvider(hold.provider()).void_(hold.stripePaymentIntentId(), hold.id());

        if (!result.success()) {
            folioPaymentRepository.save(new FolioPayment(hold.id(), hold.folioId(), hold.reservationId(), hold.kind(),
                    hold.provider(), hold.stripePaymentIntentId(), hold.cardLast4(), PaymentStatus.FAILED,
                    hold.authorizedAmount(), hold.capturedAmount(), result.message(), hold.createdAt(), LocalDateTime.now()));
            throw new RuntimeException("Failed to cancel " + hold.kind() + " hold " + hold.stripePaymentIntentId()
                                       + ": " + result.message());
        }

        return folioPaymentRepository.save(new FolioPayment(hold.id(), hold.folioId(), hold.reservationId(), hold.kind(),
                hold.provider(), hold.stripePaymentIntentId(), hold.cardLast4(), PaymentStatus.CANCELED, hold.authorizedAmount(),
                BigDecimal.ZERO, null, hold.createdAt(), LocalDateTime.now()));
    }

    public void confirmCapture(String transactionId, BigDecimal amountReceived) {
        int updated = folioPaymentRepository.markCaptured(transactionId, amountReceived);

        if (updated == 0) {
            LOGGER.debug("No FolioPayment updated for transaction {} (already captured or not found)", transactionId);
        }
    }

    public void chargeFullStay(Folio folio, BigDecimal amount, String providerName, String paymentMethodId, String customerEmail) {
        chargeFullStay(folio, amount, providerName, paymentMethodId, customerEmail, null);
    }

    public void chargeFullStay(Folio folio, BigDecimal amount, String providerName, String paymentMethodId, String customerEmail,
                               BillingAddress billingAddress) {
        LocalDateTime now = LocalDateTime.now();

        AuthResult result = providerFactory.getProvider(providerName)
                                           .sale(amount, paymentMethodId, "Full stay charge for folio " + folio.id(), customerEmail, null,
                                                   billingAddress);

        if (!result.success()) {
            throw new PaymentDeclinedException("Failed to charge full stay for folio " + folio.id() + ": " + result.message());
        }

        FolioPayment saved = folioPaymentRepository.save(new FolioPayment(0, folio.id(), null, PaymentKind.ROOM, providerName, result.transactionId(),
                result.cardLast4(), PaymentStatus.CAPTURED, amount, amount, null, now, now));
        linkTerminalTransaction(result.transactionId(), saved.id());
    }

    /**
     * Money taken toward what a folio's lines charge: room payments, plus extension and extra
     * charges run after check-in (recorded as INCIDENT_CHARGE payments). Uncaptured holds and
     * failed or cancelled payments don't count, and refunds have already come off a payment's
     * captured amount. Payments for incident charge requests pay for damage, not folio lines, so
     * they don't count either.
     */
    public BigDecimal amountPaid(int folioId) {
        return stayPayments(folioId).stream().map(FolioPayment::capturedAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** What the guest still owes on this folio: its total less what's been paid. Never negative. */
    public BigDecimal balanceDue(Folio folio) {
        return folio.total().subtract(amountPaid(folio.id())).max(BigDecimal.ZERO);
    }

    /** What's been paid beyond the folio's total, which is owed back to the guest. Never negative. */
    public BigDecimal overpayment(Folio folio) {
        return amountPaid(folio.id()).subtract(folio.total()).max(BigDecimal.ZERO);
    }

    /** Whether the guest has paid anything toward this folio. */
    public boolean hasPaid(int folioId) {
        return amountPaid(folioId).signum() > 0;
    }

    /** The payments that count toward a folio's charges, newest first. */
    private List<FolioPayment> stayPayments(int folioId) {
        Set<Integer> incidentPayments = incidentChargeRequestRepository.findByFolioId(folioId).stream()
                                                                       .map(IncidentChargeRequest::folioPaymentId)
                                                                       .filter(Objects::nonNull)
                                                                       .collect(Collectors.toSet());

        return folioPaymentRepository.findByFolioId(folioId).stream()
                                     .filter(p -> p.kind() == PaymentKind.ROOM
                                                  || (p.kind() == PaymentKind.INCIDENT_CHARGE && !incidentPayments.contains(p.id())))
                                     .filter(p -> p.status() == PaymentStatus.CAPTURED || p.status() == PaymentStatus.PARTIALLY_REFUNDED)
                                     .filter(p -> p.capturedAmount() != null && p.capturedAmount().signum() > 0)
                                     .sorted(Comparator.comparing(FolioPayment::createdAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                                                       .thenComparingInt(FolioPayment::id)
                                                       .reversed())
                                     .toList();
    }

    /**
     * Gives back {@code amount} of what the guest paid toward this folio, newest payment first and
     * never more than was paid. Card payments are refunded through their provider. Record-only and
     * outside-the-system payments are only recorded, since staff hand that money back themselves.
     * Returns how much was refunded.
     */
    public BigDecimal refund(Folio folio, BigDecimal amount) {
        BigDecimal left = amount.max(BigDecimal.ZERO);
        BigDecimal refunded = BigDecimal.ZERO;

        for (FolioPayment payment : stayPayments(folio.id())) {
            if (left.signum() <= 0) {
                break;
            }

            BigDecimal portion = left.min(payment.capturedAmount());

            RefundResult result = providerFactory.getProvider(payment.provider())
                                                 .refund(payment.stripePaymentIntentId(), portion, payment.cardLast4(), payment.id());

            if (!result.success()) {
                throw new RuntimeException("Failed to refund " + portion + " on folio " + folio.id() + ": " + result.message());
            }

            folioPaymentRepository.save(new FolioPayment(payment.id(), payment.folioId(), payment.reservationId(), payment.kind(),
                    payment.provider(), payment.stripePaymentIntentId(), payment.cardLast4(), PaymentStatus.PARTIALLY_REFUNDED,
                    payment.authorizedAmount(), payment.capturedAmount().subtract(portion), null, payment.createdAt(),
                    LocalDateTime.now()));

            left = left.subtract(portion);
            refunded = refunded.add(portion);
        }

        if (left.signum() > 0) {
            LOGGER.info("Refund on folio {} stopped at {}: only that much was paid", folio.id(), refunded);
        }

        return refunded;
    }

    /** Refunds whatever's been paid beyond the folio's total. Returns how much was refunded. */
    public BigDecimal refundOverpayment(Folio folio) {
        BigDecimal over = overpayment(folio);
        return over.signum() > 0 ? refund(folio, over) : BigDecimal.ZERO;
    }

    /**
     * Records a payment the guest made outside the system (cash, a standalone terminal, paper
     * records from before the app) as paid toward the stay. Nothing is charged.
     */
    public FolioPayment recordPaymentOutsideSystem(Folio folio, Integer reservationId, BigDecimal amount) {
        LocalDateTime now = LocalDateTime.now();

        return folioPaymentRepository.save(new FolioPayment(0, folio.id(), reservationId, PaymentKind.ROOM,
                ProviderFactory.PAID_OUTSIDE_SYSTEM_PROVIDER, "OUTSIDE-" + java.util.UUID.randomUUID(), null,
                PaymentStatus.CAPTURED, amount, amount, null, now, now));
    }

    public FolioPayment chargeCardPresent(Folio folio, BigDecimal amount, String providerName, String paymentMethodId,
                                          String description, String customerEmail) {
        AuthResult result = providerFactory.getProvider(providerName).sale(amount, paymentMethodId, description, customerEmail, null);

        if (!result.success()) {
            throw new RuntimeException("Failed to charge card-present for folio " + folio.id() + ": " + result.message());
        }

        LocalDateTime now = LocalDateTime.now();
        FolioPayment saved = folioPaymentRepository.save(new FolioPayment(0, folio.id(), null, PaymentKind.INCIDENT_CHARGE, providerName,
                result.transactionId(), result.cardLast4(), PaymentStatus.CAPTURED, amount, amount, null, now, now));
        linkTerminalTransaction(result.transactionId(), saved.id());
        return saved;
    }

    public FolioPayment chargeStoredCredential(Folio folio, ReusablePaymentCredential credential, BigDecimal amount,
                                               String description, String customerEmail) {
        AuthResult result = providerFactory.getProvider(credential.provider())
                                           .chargeStoredCredential(amount, credential.providerCustomerId(), credential.providerToken(),
                                                   description, customerEmail, null);

        if (!result.success()) {
            throw new RuntimeException("Failed to charge stored credential for folio " + folio.id() + ": " + result.message());
        }

        LocalDateTime now = LocalDateTime.now();
        return folioPaymentRepository.save(new FolioPayment(0, folio.id(), null, PaymentKind.INCIDENT_CHARGE,
                credential.provider(), result.transactionId(), result.cardLast4(), PaymentStatus.CAPTURED, amount, amount, null, now, now));
    }

    /**
     * Charges an extra added to an already-checked-in folio against the guest's card on file,
     * captured at check-in. Only usable when that credential is a real one -- if the guest was
     * checked in under record-only mode there's no real card on file to reuse, so this throws
     * {@link NoReusableCredentialException} the same way it would for a missing/expired
     * credential, letting the caller fall back to {@link #chargeExtraTerminal}.
     */
    public FolioPayment chargeExtraToCardOnFile(Folio folio, BigDecimal amount, String description, String customerEmail) {
        ReusablePaymentCredential credential = usableCardOnFile(folio.id()).orElseThrow(NoReusableCredentialException::new);

        return chargeStoredCredential(folio, credential, amount, description, customerEmail);
    }

    /** Whether the folio has a real, unexpired card on file that can be charged. */
    public boolean hasUsableCardOnFile(int folioId) {
        return usableCardOnFile(folioId).isPresent();
    }

    private Optional<ReusablePaymentCredential> usableCardOnFile(int folioId) {
        LocalDateTime now = LocalDateTime.now();

        return reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(folioId)
                                                  .stream()
                                                  .filter(c -> c.expiresAt() == null || c.expiresAt().isAfter(now))
                                                  .filter(c -> !ProviderFactory.CARD_PRESENT_RECORD_ONLY_PROVIDER.equals(c.provider()))
                                                  .findFirst();
    }

    /**
     * Charges an extra via a card-present terminal sale (or records it without a real charge if
     * no device is given and record-only mode is enabled). Used when the guest's original
     * check-in credential was itself record-only, so there's no real card on file to charge --
     * staff need to run the card again.
     */
    public FolioPayment chargeExtraTerminal(Folio folio, BigDecimal amount, String description, Integer posDeviceId,
                                            String customerEmail) {
        PaymentSourceResolver.ResolvedPayment terminal = paymentSourceResolver.resolve(new PaymentSource.Terminal(posDeviceId));

        return chargeCardPresent(folio, amount, terminal.providerName(), terminal.token(), description, customerEmail);
    }

    public record PaymentCaptureResult(FolioPayment room, List<FolioPayment> incidentals, BigDecimal outstandingBalance) {
    }
}
