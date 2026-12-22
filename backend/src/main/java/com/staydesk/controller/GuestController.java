package com.staydesk.controller;

import com.staydesk.model.EncryptedString;
import com.staydesk.model.Guest;
import com.staydesk.model.Rate;
import com.staydesk.model.request.CreateGuestRequest;
import com.staydesk.model.request.FlagGuestRequest;
import com.staydesk.model.request.GuestNoteRequest;
import com.staydesk.model.request.UpdateGuestRequest;
import com.staydesk.repository.GuestRepository;
import com.staydesk.security.PiiCipher;
import com.staydesk.service.GuestService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/guests")
public class GuestController {

    private static final Logger LOGGER = LoggerFactory.getLogger(GuestController.class);

    private final GuestRepository guestRepository;
    private final GuestService guestService;
    private final PiiCipher piiCipher;

    public GuestController(GuestRepository guestRepository, GuestService guestService, PiiCipher piiCipher) {
        this.guestRepository = guestRepository;
        this.guestService = guestService;
        this.piiCipher = piiCipher;
    }

    @GetMapping
    public List<Guest> getGuests() {
        LOGGER.info("Retrieving all guests");
        return guestRepository.findAll();
    }

    @GetMapping("{id}")
    public ResponseEntity<Guest> getGuestById(@PathVariable Integer id) {
        LOGGER.info("Retrieving guest by id {}", id);
        return guestRepository.findById(id)
                              .map(ResponseEntity::ok)
                              .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping
    public ResponseEntity<Guest> createGuest(@Valid @RequestBody CreateGuestRequest request) {
        LOGGER.info("Creating guest");

        if (!isLegacyPricingValid(request.legacyPricing(), request.legacyPricingAmount(), request.legacyRateType())) {
            return ResponseEntity.badRequest().build();
        }

        if (!isGuestNameValid(request.guestType(), request.lastName())) {
            return ResponseEntity.badRequest().build();
        }

        String emailHash = hashEmail(request.email());
        if (emailHash != null && guestRepository.findByEmailHash(emailHash).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        LocalDateTime now = LocalDateTime.now();

        Guest savedGuest = new Guest(0, new EncryptedString(request.firstName()), new EncryptedString(nullToEmpty(request.lastName())),
                emailHash == null ? null : new EncryptedString(request.email()), emailHash, new EncryptedString(request.phoneNumber()),
                piiCipher.hash(request.phoneNumber()), request.smsConsent(), false, null, null, null, false, request.legacyPricing(),
                request.legacyPricingAmount(), defaultRateType(request.legacyRateType()), request.regularGuest(), request.guestType(), "", now, now);
        Guest saved = guestRepository.save(savedGuest);
        URI location = URI.create("/guests/" + saved.id());
        return ResponseEntity.created(location).body(saved);
    }

    @PutMapping("{id}")
    public ResponseEntity<Guest> updateGuest(@PathVariable Integer id, @Valid @RequestBody UpdateGuestRequest request) {
        LOGGER.info("Updating guest {}", id);

        if (!isLegacyPricingValid(request.legacyPricing(), request.legacyPricingAmount(), request.legacyRateType())) {
            return ResponseEntity.badRequest().build();
        }

        if (!isGuestNameValid(request.guestType(), request.lastName())) {
            return ResponseEntity.badRequest().build();
        }

        Guest existing = guestRepository.findById(id).orElse(null);
        if (existing == null) {
            return ResponseEntity.notFound().build();
        }

        String emailHash = hashEmail(request.email());
        Guest updatedGuest = new Guest(id, new EncryptedString(request.firstName()), new EncryptedString(nullToEmpty(request.lastName())),
                emailHash == null ? null : new EncryptedString(request.email()), emailHash, new EncryptedString(request.phoneNumber()),
                piiCipher.hash(request.phoneNumber()), request.smsConsent(), existing.flagged(), existing.flagReason(), existing.flaggedDate(),
                existing.flaggedBy(), existing.legalHold(), request.legacyPricing(), request.legacyPricingAmount(),
                defaultRateType(request.legacyRateType()), request.regularGuest(), request.guestType(), existing.notes(),
                existing.createdAt(), LocalDateTime.now());

        return ResponseEntity.ok(guestService.updateGuest(updatedGuest));
    }

    private String hashEmail(String email) {
        return email == null || email.isBlank() ? null : piiCipher.hash(email.strip().toLowerCase());
    }

    private boolean isLegacyPricingValid(boolean legacyPricing, BigDecimal legacyPricingAmount, Rate.RateType legacyRateType) {
        return !legacyPricing || (legacyPricingAmount != null && legacyPricingAmount.compareTo(BigDecimal.ZERO) > 0
                && legacyRateType != null);
    }

    /**
     * legacyRateType is only meaningful while legacyPricing is on, so requests that leave it out
     * (or guests without legacy pricing at all) fall back to NIGHTLY rather than storing a null.
     */
    private Rate.RateType defaultRateType(Rate.RateType legacyRateType) {
        return legacyRateType == null ? Rate.RateType.NIGHTLY : legacyRateType;
    }

    /**
     * A BUSINESS guest only needs a name in firstName (the organization name) - lastName is
     * optional. An INDIVIDUAL guest still needs both, matching the original first/last requirement.
     */
    private boolean isGuestNameValid(Guest.GuestType guestType, String lastName) {
        return guestType == Guest.GuestType.BUSINESS || (lastName != null && !lastName.isBlank());
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    @PostMapping("{id}/flag")
    public ResponseEntity<Guest> flagGuest(@PathVariable Integer id, @RequestBody FlagGuestRequest request,
                                           @AuthenticationPrincipal Jwt jwt) {
        LOGGER.info("Flagging guest {}", id);
        return ResponseEntity.ok(guestService.flagGuest(id, request.reason(), UUID.fromString(jwt.getSubject())));
    }

    @DeleteMapping("{id}/flag")
    public ResponseEntity<Guest> unflagGuest(@PathVariable Integer id) {
        LOGGER.info("Unflagging guest {}", id);
        return ResponseEntity.ok(guestService.unflagGuest(id));
    }

    @PostMapping("{id}/legal-hold")
    public ResponseEntity<Guest> setLegalHold(@PathVariable Integer id) {
        LOGGER.info("Placing legal hold on guest {}", id);
        return ResponseEntity.ok(guestService.setLegalHold(id));
    }

    @DeleteMapping("{id}/legal-hold")
    public ResponseEntity<Guest> clearLegalHold(@PathVariable Integer id) {
        LOGGER.info("Clearing legal hold on guest {}", id);
        return ResponseEntity.ok(guestService.clearLegalHold(id));
    }

    @PostMapping("{id}/note")
    public ResponseEntity<Guest> setNotes(@PathVariable Integer id, @RequestBody GuestNoteRequest request) {
        LOGGER.info("Setting notes on guest {}", id);
        return ResponseEntity.ok(guestService.setNotes(id, request.notes()));
    }
}