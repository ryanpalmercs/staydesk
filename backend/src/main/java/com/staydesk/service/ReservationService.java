package com.staydesk.service;

import com.staydesk.exception.AlreadyCheckedInException;
import com.staydesk.exception.AlreadyCheckedOutException;
import com.staydesk.exception.CannotCancelException;
import com.staydesk.exception.CardPresentRecordOnlyDisabledException;
import com.staydesk.exception.DateConflictException;
import com.staydesk.exception.FolioNotFoundException;
import com.staydesk.exception.InvalidReservationException;
import com.staydesk.exception.NoReusableCredentialException;
import com.staydesk.exception.NoRoomAvailableException;
import com.staydesk.exception.PosDeviceNotFoundException;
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
import com.staydesk.model.ReusablePaymentCredential;
import com.staydesk.model.RoomType;
import com.staydesk.model.dto.BillingAddress;
import com.staydesk.model.dto.CheckInEstimateResponse;
import com.staydesk.model.dto.CheckInResult;
import com.staydesk.model.dto.ExtendStayResult;
import com.staydesk.model.dto.ReservationEstimateResponse;
import com.staydesk.model.request.CreateMultiRoomReservationRequest;
import com.staydesk.model.dto.SyncFoliosResult;
import com.staydesk.model.request.BacklogCheckInRequest;
import com.staydesk.provider.ProviderFactory;
import com.staydesk.repository.FolioRepository;
import com.staydesk.repository.GuestRepository;
import com.staydesk.repository.PosDeviceRepository;
import com.staydesk.repository.ReservationRepository;
import com.staydesk.repository.ReusablePaymentCredentialRepository;
import com.staydesk.repository.RoomRepository;
import com.staydesk.repository.RoomTypeAvailabilityRepository;
import com.staydesk.repository.RoomTypeRepository;
import com.staydesk.reservation.StayCharges;
import com.staydesk.reservation.pricing.StayPricing;
import com.staydesk.reservation.pricing.StayQuote;
import com.staydesk.reservation.pricing.StayRequest;
import com.staydesk.security.PiiCipher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Objects;
import java.util.List;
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
    private final LockPasscodeService lockPasscodeService;
    private final ProviderFactory providerFactory;
    private final PosDeviceRepository posDeviceRepository;
    private final PaymentCredentialService paymentCredentialService;
    private final PiiCipher piiCipher;
    private final ReusablePaymentCredentialRepository reusablePaymentCredentialRepository;
    private final HousekeepingService housekeepingService;

    private static final String BACKLOG_PLACEHOLDER_PHONE = "0000000000";
    private static final int STANDARD_CHECK_IN_HOUR = 15;

    public ReservationService(ReservationRepository reservationRepository, RoomRepository roomRepository,
                              RoomTypeRepository roomTypeRepository, RoomTypeAvailabilityRepository roomTypeAvailabilityRepository,
                              FolioRepository folioRepository,
                              StayPricing stayPricing, StayCharges stayCharges,
                              PaymentService paymentService, FolioService folioService,
                              GuestRepository guestRepository, SmsService smsService, EmailService emailService,
                              LockPasscodeService lockPasscodeService, ProviderFactory providerFactory,
                              PosDeviceRepository posDeviceRepository,
                              PaymentCredentialService paymentCredentialService, PiiCipher piiCipher,
                              ReusablePaymentCredentialRepository reusablePaymentCredentialRepository,
                              HousekeepingService housekeepingService) {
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
        this.lockPasscodeService = lockPasscodeService;
        this.providerFactory = providerFactory;
        this.posDeviceRepository = posDeviceRepository;
        this.paymentCredentialService = paymentCredentialService;
        this.piiCipher = piiCipher;
        this.reusablePaymentCredentialRepository = reusablePaymentCredentialRepository;
        this.housekeepingService = housekeepingService;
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

    private BigDecimal computeFirstNightAmount(Reservation reservation) {
        return quote(reservation).nights().getFirst().amount();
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

        if (chargeableChannel && chargeRoomNow) {
            paymentService.chargeFullStay(updatedFolio, updatedFolio.total(), providerFactory.getPaymentProviderName(), roomPaymentMethodId,
                    resolveGuestEmail(savedReservation.guestId()), billingAddress);
        }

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

    @Transactional
    public Folio settleWalkInStay(int folioId, String roomPaymentMethodId) {
        return settleWalkInStayInternal(folioId, providerFactory.getPaymentProviderName(), roomPaymentMethodId);
    }

    @Transactional
    public Folio settleWalkInStayTerminal(int folioId, Integer posDeviceId) {
        String paymentMethodToken;

        if (posDeviceId != null) {
            paymentMethodToken = posDeviceRepository.findById(posDeviceId)
                                                    .orElseThrow(PosDeviceNotFoundException::new)
                                                    .deviceId();
        } else if (providerFactory.isCardPresentRecordOnly()) {
            paymentMethodToken = "no-device-record-only";
        } else {
            throw new CardPresentRecordOnlyDisabledException();
        }

        return settleWalkInStayInternal(folioId, providerFactory.getCardPresentProviderName(), paymentMethodToken);
    }

    private Folio settleWalkInStayInternal(int folioId, String providerName, String paymentToken) {
        Folio folio = folioRepository.findById(folioId).orElseThrow(FolioNotFoundException::new);

        List<Reservation> reservations = reservationRepository.findByFolioId(folioId);

        if (reservations.isEmpty()) {
            throw new FolioNotFoundException();
        }

        if (paymentService.isRoomPaymentSettled(folioId)) {
            throw new StayAlreadySettledException();
        }

        BigDecimal combinedAmount = reservations.stream()
                                                .map(this::estimateStayAmount)
                                                .reduce(BigDecimal.ZERO, BigDecimal::add);

        paymentService.chargeFullStay(folio, combinedAmount, providerName, paymentToken,
                resolveGuestEmail(reservations.getFirst().guestId()));

        return folio;
    }

    private BigDecimal estimateStayAmount(Reservation reservation) {
        return quote(reservation).total();
    }

    /** {@code rateType} is accepted for API compatibility and ignored: the tier comes from the nights. */
    public ReservationEstimateResponse estimateTotal(Rate.RateType rateType, int guestCount, LocalDate checkInDate,
                                                     LocalDate checkOutDate, Integer guestId) {
        BigDecimal total = quote(checkInDate, checkOutDate, guestCount, null, guestId).total();

        return new ReservationEstimateResponse(total, BigDecimal.ZERO, total);
    }

    public ReservationEstimateResponse estimateTotalWithExtras(Rate.RateType rateType, int guestCount, LocalDate checkInDate,
                                                               LocalDate checkOutDate, Integer guestId,
                                                               List<FolioService.ExtraSelection> extraSelections) {
        BigDecimal roomTotal = quote(checkInDate, checkOutDate, guestCount, null, guestId).total();

        long nights = ChronoUnit.DAYS.between(checkInDate, checkOutDate);
        BigDecimal total = roomTotal.add(folioService.priceExtras(extraSelections, nights));

        return new ReservationEstimateResponse(total, BigDecimal.ZERO, total);
    }

    /**
     * Applies an edit. Only the stay's facts are taken from {@code changes}: dates, guest count, room
     * type, guest and special requests. Status, check-in/out timestamps, channel, creation time and
     * rate tier always come from the server. A checked-in guest's check-in date and room type are
     * locked (use Move Room to change rooms). A stay that's over can't be edited.
     */
    @Transactional
    public Reservation updateReservation(int id, Reservation changes) {
        Reservation existing = reservationRepository.findById(id)
                                                    .orElseThrow(ReservationNotFoundException::new);

        switch (existing.status()) {
            case CHECKED_OUT, CANCELLED, NO_SHOW -> throw new InvalidReservationException();
            default -> { }
        }

        if (existing.status() == Reservation.ReservationStatus.CHECKED_IN
                && (!changes.checkInDate().equals(existing.checkInDate()) || !Objects.equals(changes.roomTypeId(), existing.roomTypeId()))) {
            throw new InvalidReservationException();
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
        stayCharges.repriceIfActive(saved);

        return saved;
    }

    @Transactional
    public void deleteReservation(int id) {
        reservationRepository.findById(id)
                             .orElseThrow(ReservationNotFoundException::new);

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

    /**
     * Lets staff assign a specific room to a CONFIRMED reservation ahead of check-in (e.g. a phone
     * or future-dated walk-in booking), without any of check-in's side effects - no charge, no
     * incidentals hold, no lock passcode. Re-assignable, and the room doesn't have to match the
     * reservation's current room type - editing a booking to a different type re-points roomTypeId
     * at whichever room actually gets picked, same as moveRoom does for a CHECKED_IN guest.
     */
    @Transactional
    public Reservation assignRoom(int id, int newRoomId) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        if (reservation.status() != Reservation.ReservationStatus.CONFIRMED) {
            throw new InvalidReservationException();
        }

        Room newRoom = roomRepository.findById(newRoomId).orElseThrow(RoomNotFoundException::new);

        boolean available = roomRepository.findAvailableOfType(newRoom.roomTypeId(), reservation.checkOutDate(), reservation.checkInDate(), id)
                                          .stream()
                                          .anyMatch(r -> r.id() == newRoom.id());

        if (!available) {
            throw new NoRoomAvailableException();
        }

        reservationRepository.moveRoom(id, newRoom.id(), newRoom.roomTypeId());

        return reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
    }

    @Transactional
    public CheckInResult checkIn(int id, int roomId, String incidentalsPaymentMethodId, String roomPaymentMethodId) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        if (reservation.status().equals(Reservation.ReservationStatus.CHECKED_IN)) {
            throw new AlreadyCheckedInException();
        } else if (!reservation.status().equals(Reservation.ReservationStatus.CONFIRMED)) {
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

        if (!paymentService.isRoomPaymentSettled(folio.id())) {
            paymentService.chargeFullStay(folio, folio.total(), providerFactory.getPaymentProviderName(), roomPaymentMethodId,
                    resolveGuestEmail(reservation.guestId()));
        }

        paymentService.createIncidentalHold(folio, id, providerFactory.getPaymentProviderName(), incidentalsPaymentMethodId,
                resolveGuestEmail(reservation.guestId()));

        Reservation checkedIn = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);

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
    public CheckInResult checkInTerminal(int id, int roomId, Integer posDeviceId) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        if (reservation.status().equals(Reservation.ReservationStatus.CHECKED_IN)) {
            throw new AlreadyCheckedInException();
        } else if (!reservation.status().equals(Reservation.ReservationStatus.CONFIRMED)) {
            throw new InvalidReservationException();
        }

        String paymentMethodToken;

        if (posDeviceId != null) {
            paymentMethodToken = posDeviceRepository.findById(posDeviceId)
                                                    .orElseThrow(PosDeviceNotFoundException::new)
                                                    .deviceId();
        } else if (providerFactory.isCardPresentRecordOnly()) {
            paymentMethodToken = "no-device-record-only";
        } else {
            throw new CardPresentRecordOnlyDisabledException();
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

        if (!paymentService.isRoomPaymentSettled(folio.id())) {
            paymentService.chargeFullStay(folio, folio.total(), providerFactory.getCardPresentProviderName(), paymentMethodToken,
                    resolveGuestEmail(reservation.guestId()));
        }

        paymentService.createIncidentalHold(folio, id, providerFactory.getCardPresentProviderName(), paymentMethodToken,
                resolveGuestEmail(reservation.guestId()));

        Reservation checkedIn = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);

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
    public Reservation payFullStayNow(int id, String roomPaymentMethodId) {
        Reservation reservation = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);

        if (!reservation.channel().equals(Reservation.Channel.WALK_IN)
                || !reservation.status().equals(Reservation.ReservationStatus.CONFIRMED)) {
            throw new InvalidReservationException();
        }

        if (paymentService.isRoomPaymentSettled(reservation.folioId())) {
            throw new StayAlreadySettledException();
        }

        Folio folio = stayCharges.reprice(reservation);

        paymentService.chargeFullStay(folio, folio.total(), providerFactory.getPaymentProviderName(), roomPaymentMethodId,
                resolveGuestEmail(reservation.guestId()));

        return reservation;
    }

    @Transactional
    public Reservation payFullStayNowTerminal(int id, Integer posDeviceId) {
        String paymentMethodToken;

        if (posDeviceId != null) {
            paymentMethodToken = posDeviceRepository.findById(posDeviceId)
                                                    .orElseThrow(PosDeviceNotFoundException::new)
                                                    .deviceId();
        } else if (providerFactory.isCardPresentRecordOnly()) {
            paymentMethodToken = "no-device-record-only";
        } else {
            throw new CardPresentRecordOnlyDisabledException();
        }

        Reservation reservation = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);

        if (!reservation.channel().equals(Reservation.Channel.WALK_IN)
                || !reservation.status().equals(Reservation.ReservationStatus.CONFIRMED)) {
            throw new InvalidReservationException();
        }

        if (paymentService.isRoomPaymentSettled(reservation.folioId())) {
            throw new StayAlreadySettledException();
        }

        Folio folio = stayCharges.reprice(reservation);

        paymentService.chargeFullStay(folio, folio.total(), providerFactory.getCardPresentProviderName(), paymentMethodToken,
                resolveGuestEmail(reservation.guestId()));

        return reservation;
    }

    public CheckInEstimateResponse estimateCheckInCharge(int id) {
        Reservation reservation = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
        Folio folio = folioRepository.getFolioByReservationId(reservation.id()).orElseThrow(FolioNotFoundException::new);

        return new CheckInEstimateResponse(folio.total(), !paymentService.isRoomPaymentSettled(folio.id()));
    }

    @Transactional
    public Reservation backlogCheckIn(BacklogCheckInRequest request) {
        if (!request.checkOutDate().isAfter(request.checkInDate())) {
            throw new InvalidReservationException();
        }

        Room room = roomRepository.findById(request.roomId()).orElseThrow(RoomNotFoundException::new);

        if (room.status() == Room.RoomStatus.MAINTENANCE) {
            throw new RoomUnavailableException();
        }

        boolean hasConflict = !reservationRepository.findOverlapping(room.id(), request.checkOutDate(), request.checkInDate()).isEmpty();

        if (hasConflict) {
            throw new RoomUnavailableException();
        }

        Guest guest = findOrCreateBacklogGuest(request);

        LocalDateTime now = LocalDateTime.now();

        String confirmationCode = generateUniqueConfirmationCode();

        Rate.RateType rateType = request.rateType() != null ? request.rateType() : Rate.RateType.NIGHTLY;
        int guestCount = request.guestCount() != null ? request.guestCount() : 1;

        Folio savedFolio = folioRepository.save(new Folio(0, Folio.FolioStatus.OPEN, BigDecimal.ZERO, null, now, now));

        Reservation savedReservation = reservationRepository.save(new Reservation(0, savedFolio.id(), guest.id(), room.id(), room.roomTypeId(),
                request.checkInDate(), request.checkOutDate(), Reservation.ReservationStatus.CHECKED_IN,
                request.checkInDate().atTime(STANDARD_CHECK_IN_HOUR, 0), null, rateType, guestCount,
                Reservation.Channel.WALK_IN, false, now, now, confirmationCode, null));

        return savedReservation;
    }

    /**
     * backlogCheckIn (and any other CHECKED_IN reservation that's fallen behind) leaves its folio
     * missing room charges - no payment is ever touched here, only the folio ledger, since backlog
     * entries already got paid some other way the system doesn't know about. Reuses the exact same
     * remaining-periods reconciliation checkIn/checkInTerminal/checkOut already do, so a reservation
     * that's already fully posted is a no-op.
     */
    /** Reprices every checked-in reservation's open folio. Replaced by past-dated bookings in #502. */
    @Transactional
    public SyncFoliosResult syncBacklogFolios() {
        List<String> synced = new ArrayList<>();

        reservationRepository.findAll().stream()
                             .filter(r -> r.status() == Reservation.ReservationStatus.CHECKED_IN)
                             .forEach(r -> stayCharges.repriceIfActive(r).ifPresent(folio -> synced.add(r.confirmationCode())));

        return new SyncFoliosResult(synced.size(), synced);
    }

    private Guest findOrCreateBacklogGuest(BacklogCheckInRequest request) {
        String email = request.email() != null && !request.email().isBlank()
                ? request.email().strip().toLowerCase()
                : "backlog." + UUID.randomUUID() + "@placeholder.martinhousemotel.local";

        String phoneNumber = request.phoneNumber() != null && !request.phoneNumber().isBlank()
                ? request.phoneNumber()
                : BACKLOG_PLACEHOLDER_PHONE;

        String emailHash = piiCipher.hash(email);

        return guestRepository.findByEmailHash(emailHash).orElseGet(() -> {
            LocalDateTime createdAt = LocalDateTime.now();

            return guestRepository.save(new Guest(0, new EncryptedString(request.firstName()), new EncryptedString(request.lastName()),
                    new EncryptedString(email), emailHash, new EncryptedString(phoneNumber), piiCipher.hash(phoneNumber), false,
                    false, null, null, null, false, false, null, Rate.RateType.NIGHTLY, false, Guest.GuestType.INDIVIDUAL,
                    "", createdAt, createdAt));
        });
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

        Folio folio = stayCharges.reprice(reservation);

        boolean isLastActiveReservation = !reservationRepository.existsOtherActiveByFolioId(reservation.folioId(), id);

        if (isLastActiveReservation) {
            Folio closedFolio = folioRepository.save(new Folio(folio.id(), Folio.FolioStatus.CLOSED,
                    folio.total(), folio.paidAt(), folio.createdAt(), now));

            if (!paymentService.requiresManualCapture(closedFolio)) {
                paymentService.capture(closedFolio);
                folioRepository.save(new Folio(closedFolio.id(), closedFolio.status(),
                        closedFolio.total(), LocalDateTime.now(), closedFolio.createdAt(), LocalDateTime.now()));
            }

            paymentCredentialService.scheduleExpiry(folio.id(), now.plusDays(30));
        }

        return reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
    }

    /**
     * Relocates an already-CHECKED_IN guest to a different physical room - same type or a
     * different one (e.g. a flooded room forcing a move to whatever's actually available).
     * Folio/pricing is untouched: the guest keeps what they already agreed to pay, they're just
     * physically somewhere else now. The old room's door passcode is revoked and a new one issued
     * for the new room, same as check-in does.
     */
    @Transactional
    public Reservation moveRoom(int id, int newRoomId) {
        Reservation reservation = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);

        if (reservation.status() != Reservation.ReservationStatus.CHECKED_IN) {
            throw new InvalidReservationException();
        }

        if (reservation.roomId() != null && reservation.roomId() == newRoomId) {
            throw new InvalidReservationException();
        }

        Room newRoom = roomRepository.findById(newRoomId).orElseThrow(RoomNotFoundException::new);

        boolean available = roomRepository.findAvailableOfType(newRoom.roomTypeId(), reservation.checkOutDate(), LocalDate.now(), id)
                                          .stream()
                                          .anyMatch(r -> r.id() == newRoom.id());

        if (!available) {
            throw new NoRoomAvailableException();
        }

        lockPasscodeService.revokePasscodes(id);
        reservationRepository.moveRoom(id, newRoom.id(), newRoom.roomTypeId());

        Reservation moved = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);

        LockPasscodeService.PasscodeResult passcodeResult = lockPasscodeService.issuePasscode(moved, newRoom);

        if (passcodeResult.outcome() == LockPasscodeService.PasscodeResult.Outcome.ISSUED && moved.guestId() != null) {
            guestRepository.findById(moved.guestId()).ifPresent(guest -> {
                if (guest.smsConsent()) {
                    smsService.sendCheckInComplete(guest, newRoom.roomNumber(), passcodeResult.passcode());
                }

                emailService.sendCheckInComplete(guest, newRoom.roomNumber(), passcodeResult.passcode());
            });
        }

        return moved;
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

    private Reservation saveExtendedReservation(ExtendStayContext ctx) {
        return reservationRepository.save(ctx.extended());
    }

    @Transactional
    public ExtendStayResult extendStay(int id, LocalDate newCheckOutDate) {
        ExtendStayContext ctx = prepareExtendStay(id, newCheckOutDate);

        ReusablePaymentCredential credential = reusablePaymentCredentialRepository.findByFolioIdAndRevokedFalse(ctx.folio().id())
                .stream()
                .filter(c -> c.expiresAt() == null || c.expiresAt().isAfter(ctx.now()))
                .filter(c -> !ProviderFactory.CARD_PRESENT_RECORD_ONLY_PROVIDER.equals(c.provider()))
                .findFirst()
                .orElseThrow(NoReusableCredentialException::new);

        paymentService.chargeStoredCredential(ctx.folio(), credential, ctx.chargeAmount(), "Stay extension to " + newCheckOutDate,
                resolveGuestEmail(ctx.reservation().guestId()));

        Reservation saved = saveExtendedReservation(ctx);

        return new ExtendStayResult(saved, ctx.chargeAmount());
    }

    @Transactional
    public ExtendStayResult extendStayTerminal(int id, LocalDate newCheckOutDate, Integer posDeviceId) {
        String paymentMethodToken;

        if (posDeviceId != null) {
            paymentMethodToken = posDeviceRepository.findById(posDeviceId)
                                                    .orElseThrow(PosDeviceNotFoundException::new)
                                                    .deviceId();
        } else if (providerFactory.isCardPresentRecordOnly()) {
            paymentMethodToken = "no-device-record-only";
        } else {
            throw new CardPresentRecordOnlyDisabledException();
        }

        ExtendStayContext ctx = prepareExtendStay(id, newCheckOutDate);

        paymentService.chargeCardPresent(ctx.folio(), ctx.chargeAmount(), providerFactory.getCardPresentProviderName(),
                paymentMethodToken, "Stay extension to " + newCheckOutDate, resolveGuestEmail(ctx.reservation().guestId()));

        Reservation saved = saveExtendedReservation(ctx);

        return new ExtendStayResult(saved, ctx.chargeAmount());
    }

    @Transactional
    public Reservation cancelReservation(int id) {
        Reservation reservation = reservationRepository.findById(id)
                                                       .orElseThrow(ReservationNotFoundException::new);

        if (reservation.status().equals(Reservation.ReservationStatus.CHECKED_OUT) || reservation.status().equals(Reservation.ReservationStatus.CHECKED_IN)) {
            throw new CannotCancelException();
        }

        boolean isLastActiveReservation = !reservationRepository.existsOtherActiveByFolioId(reservation.folioId(), id);

        folioRepository.findById(reservation.folioId())
                       .ifPresent(f -> {
                           if (isLastActiveReservation) {
                               paymentService.cancelOpenHolds(f);
                               folioRepository.closeFolio(f.id());
                           } else {
                               paymentService.refundReservationShare(f, estimateStayAmount(reservation), BigDecimal.ZERO);
                           }
                       });

        return reservationRepository.save(new Reservation(id, reservation.folioId(), reservation.guestId(), reservation.roomId(), reservation.roomTypeId(),
                reservation.checkInDate(), reservation.checkOutDate(), Reservation.ReservationStatus.CANCELLED, reservation.checkedInAt(),
                reservation.checkedOutAt(), reservation.rateType(), reservation.guestCount(), reservation.channel(), reservation.legalHold(),
                reservation.createdAt(), LocalDateTime.now(), reservation.confirmationCode(), reservation.specialRequests()));
    }

    @Transactional
    public Reservation markNoShow(int id) {
        Reservation reservation = reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);

        if (!reservation.status().equals(Reservation.ReservationStatus.CONFIRMED)) {
            throw new InvalidReservationException();
        }

        boolean isLastActiveReservation = !reservationRepository.existsOtherActiveByFolioId(reservation.folioId(), id);

        folioRepository.findById(reservation.folioId())
                       .ifPresent(f -> {
                           if (paymentService.isRoomPaymentSettled(f.id())) {
                               BigDecimal firstNightAmount = computeFirstNightAmount(reservation);
                               paymentService.refundReservationShare(f, estimateStayAmount(reservation), firstNightAmount);

                               if (isLastActiveReservation) {
                                   folioRepository.closeFolio(f.id());
                               }
                           } else if (isLastActiveReservation) {
                               paymentService.cancelOpenHolds(f);
                               folioRepository.closeFolio(f.id());
                           }
                       });

        return reservationRepository.save(new Reservation(id, reservation.folioId(), reservation.guestId(), reservation.roomId(), reservation.roomTypeId(),
                reservation.checkInDate(), reservation.checkOutDate(), Reservation.ReservationStatus.NO_SHOW, reservation.checkedInAt(),
                reservation.checkedOutAt(), reservation.rateType(), reservation.guestCount(), reservation.channel(), reservation.legalHold(),
                reservation.createdAt(), LocalDateTime.now(), reservation.confirmationCode(), reservation.specialRequests()));
    }

    @Transactional
    public Reservation setLegalHold(int id) {
        reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
        reservationRepository.setLegalHold(id);
        return reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
    }

    @Transactional
    public Reservation clearLegalHold(int id) {
        reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
        reservationRepository.clearLegalHold(id);
        return reservationRepository.findById(id).orElseThrow(ReservationNotFoundException::new);
    }

    private record ReservationDraftResult(Reservation reservation, Folio folio, BigDecimal estimatedStayAmount) {
    }
}
