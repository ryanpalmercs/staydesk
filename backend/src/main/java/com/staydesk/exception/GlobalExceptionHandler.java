package com.staydesk.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(AlreadyClockedInException.class)
    public ResponseEntity<String> handleAlreadyClockedInException(AlreadyClockedInException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(NotClockedInException.class)
    public ResponseEntity<String> handleNotClockedInException(NotClockedInException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(GuestNotFoundException.class)
    public ResponseEntity<String> handleGuestNotFoundException(GuestNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(RoomTypeNotFoundException.class)
    public ResponseEntity<String> handleRoomTypeNotFoundException(RoomTypeNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(RoomTypeUnavailableException.class)
    public ResponseEntity<String> handleRoomTypeUnavailableException(RoomTypeUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ex.getMessage());
    }

    @ExceptionHandler(NoRoomAvailableException.class)
    public ResponseEntity<String> handleNoRoomAvailableException(NoRoomAvailableException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(PosDeviceNotFoundException.class)
    public ResponseEntity<String> handlePosDeviceNotFoundException(PosDeviceNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(AccountAlreadyExistsException.class)
    public ResponseEntity<String> handleAccountAlreadyExistsException(AccountAlreadyExistsException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(NoReusableCredentialException.class)
    public ResponseEntity<String> handleNoReusableCredentialException(NoReusableCredentialException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(FolioNotClosedException.class)
    public ResponseEntity<String> handleFolioNotClosedException(FolioNotClosedException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(IncidentChargeRequestNotFoundException.class)
    public ResponseEntity<String> handleIncidentChargeRequestNotFoundException(IncidentChargeRequestNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(IncidentChargeAlreadyDecidedException.class)
    public ResponseEntity<String> handleIncidentChargeAlreadyDecidedException(IncidentChargeAlreadyDecidedException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(FolioNotFoundException.class)
    public ResponseEntity<String> handleFolioNotFoundException(FolioNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(CardPresentRecordOnlyDisabledException.class)
    public ResponseEntity<String> handleCardPresentRecordOnlyDisabledException(CardPresentRecordOnlyDisabledException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(PaymentDeclinedException.class)
    public ResponseEntity<String> handlePaymentDeclinedException(PaymentDeclinedException ex) {
        return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED).body(ex.getMessage());
    }

    @ExceptionHandler(BookingBlockedException.class)
    public ResponseEntity<String> handleBookingBlockedException(BookingBlockedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ex.getMessage());
    }

    @ExceptionHandler(RemoteCheckInTokenInvalidException.class)
    public ResponseEntity<String> handleRemoteCheckInTokenInvalidException(RemoteCheckInTokenInvalidException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler({AlreadyCheckedInException.class, AlreadyCheckedOutException.class, CannotCancelException.class})
    public ResponseEntity<String> handleStatusConflict(RuntimeException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(ApprovalRequiredException.class)
    public ResponseEntity<String> handleApprovalRequiredException(ApprovalRequiredException ex) {
        return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED).body(ex.getMessage());
    }

    @ExceptionHandler(ManagerApprovalDeniedException.class)
    public ResponseEntity<String> handleManagerApprovalDeniedException(ManagerApprovalDeniedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ex.getMessage());
    }

    @ExceptionHandler(FolioClosedException.class)
    public ResponseEntity<String> handleFolioClosedException(FolioClosedException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(StayAlreadySettledException.class)
    public ResponseEntity<String> handleStayAlreadySettledException(StayAlreadySettledException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(RoomNotFoundException.class)
    public ResponseEntity<String> handleRoomNotFoundException(RoomNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(RoomUnavailableException.class)
    public ResponseEntity<String> handleRoomUnavailableException(RoomUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(InvalidReservationException.class)
    public ResponseEntity<String> handleInvalidReservationException(InvalidReservationException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ex.getMessage());
    }

    @ExceptionHandler(ReservationNotFoundException.class)
    public ResponseEntity<String> handleReservationNotFoundException(ReservationNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(RateNotFoundException.class)
    public ResponseEntity<String> handleRateNotFoundException(RateNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(RateOverrideNotFoundException.class)
    public ResponseEntity<String> handleRateOverrideNotFoundException(RateOverrideNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(RateOverrideOverlapException.class)
    public ResponseEntity<String> handleRateOverrideOverlapException(RateOverrideOverlapException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(InvalidRateOverrideException.class)
    public ResponseEntity<String> handleInvalidRateOverrideException(InvalidRateOverrideException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ex.getMessage());
    }

    @ExceptionHandler(DateConflictException.class)
    public ResponseEntity<String> handleDateConflictException(DateConflictException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(HousekeepingStatusAlreadySetException.class)
    public ResponseEntity<String> handleHousekeepingStatusAlreadySetException(HousekeepingStatusAlreadySetException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ex.getMessage());
    }

    @ExceptionHandler(InvalidHousekeepingTransitionException.class)
    public ResponseEntity<String> handleInvalidHousekeepingTransitionException(InvalidHousekeepingTransitionException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ex.getMessage());
    }

    @ExceptionHandler(InvalidHousekeepingAssignmentException.class)
    public ResponseEntity<String> handleInvalidHousekeepingAssignmentException(InvalidHousekeepingAssignmentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ex.getMessage());
    }

    @ExceptionHandler(InventoryItemNotFoundException.class)
    public ResponseEntity<String> handleInventoryItemNotFoundException(InventoryItemNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ex.getMessage());
    }

    @ExceptionHandler(AddOnNotGuestBookableException.class)
    public ResponseEntity<String> handleAddOnNotGuestBookableException(AddOnNotGuestBookableException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ex.getMessage());
    }
}
