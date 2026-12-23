package com.staydesk.repository;

import com.staydesk.model.Reservation;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface ReservationRepository extends ListCrudRepository<Reservation, Integer> {

    @Query("SELECT * FROM reservations WHERE room_id = :roomId AND check_in_date < :checkOut AND check_out_date > :checkIn AND status NOT IN ('CANCELLED', 'CHECKED_OUT', 'NO_SHOW')")
    List<Reservation> findOverlapping(@Param("roomId") int roomId, @Param("checkOut") LocalDate checkOut,
                                      @Param("checkIn") LocalDate checkIn);

    @Query("SELECT * FROM reservations WHERE room_id = :roomId AND status NOT IN ('CANCELLED', 'CHECKED_OUT', 'NO_SHOW') ORDER BY check_in_date")
    List<Reservation> findActiveByRoomId(@Param("roomId") int roomId);

    @Query("SELECT * FROM reservations WHERE status = 'CONFIRMED' AND check_in_date < :date")
    List<Reservation> findNoShowCandidates(@Param("date") LocalDate date);

    @Query("SELECT * FROM reservations WHERE status = 'CONFIRMED' AND channel IN ('PHONE', 'ONLINE') AND check_in_date <= :date")
    List<Reservation> findDueForRemoteCheckInLink(@Param("date") LocalDate date);

    // Reservations whose price may change when a rate override for this rateType/guestCount is
    // created, updated, or deleted over [startDate, endDate). StayCharges.repriceIfActive skips any
    // that can't change, so this only needs to narrow down candidates, not be exact.
    @Query("""
            SELECT * FROM reservations
            WHERE rate_type = :rateType AND guest_count = :guestCount
              AND check_in_date < :endDate AND check_out_date > :startDate
              AND status NOT IN ('CANCELLED', 'CHECKED_OUT', 'NO_SHOW')
            """)
    List<Reservation> findActiveByRateTypeAndGuestCountOverlapping(@Param("rateType") String rateType,
                                                                    @Param("guestCount") int guestCount,
                                                                    @Param("startDate") LocalDate startDate,
                                                                    @Param("endDate") LocalDate endDate);

    @Modifying
    @Query("UPDATE reservations SET room_id = :roomId WHERE id = :id")
    void assignRoom(@Param("id") Integer id, @Param("roomId") Integer roomId);

    // Also updates room_type_id, not just room_id - moving a CHECKED_IN guest to a room of a
    // different type has to keep the reservation's own room type in sync, since room-type
    // capacity/occupancy math (RoomTypeAvailabilityRepository et al.) keys off it, not room_id.
    @Modifying
    @Query("UPDATE reservations SET room_id = :roomId, room_type_id = :roomTypeId WHERE id = :id")
    void moveRoom(@Param("id") Integer id, @Param("roomId") Integer roomId, @Param("roomTypeId") Integer roomTypeId);

    @Modifying
    @Query("UPDATE reservations SET status = 'CHECKED_IN', checked_in_at = now() WHERE id = :id")
    void updateReservationStatusToCheckedIn(@Param("id") Integer id);

    @Modifying
    @Query("UPDATE reservations SET check_out_date = :checkOutDate, updated_at = now() WHERE id = :id")
    void updateCheckOutDate(@Param("id") Integer id, @Param("checkOutDate") LocalDate checkOutDate);

    @Modifying
    @Query("UPDATE reservations SET status = 'CHECKED_OUT', checked_out_at = now() WHERE id = :id")
    void updateReservationStatusToCheckedOut(@Param("id") Integer id);

    @Modifying
    @Query("UPDATE reservations SET legal_hold = TRUE WHERE id = :id")
    void setLegalHold(@Param("id") Integer id);

    @Modifying
    @Query("UPDATE reservations SET legal_hold = FALSE WHERE id = :id")
    void clearLegalHold(@Param("id") Integer id);

    List<Reservation> findByGuestId(Integer guestId);

    boolean existsByConfirmationCode(String confirmationCode);

    @Modifying
    @Query("UPDATE reservations SET guest_id = NULL WHERE guest_id = :guestId")
    void anonymizeByGuestId(@Param("guestId") Integer guestId);

    List<Reservation> findByFolioId(Integer folioId);

    // Booked walk-ins whose folio still has a balance: its total is more than what's been paid
    // toward it (room payments, plus extension and extra charges; not incident charges). Must
    // agree with PaymentService.amountPaid.
    @Query("""
            SELECT r.* FROM reservations r
            JOIN folios f ON f.id = r.folio_id
            WHERE r.channel = 'WALK_IN' AND r.status = 'CONFIRMED'
            AND f.total > COALESCE((
                SELECT SUM(fp.captured_amount) FROM folio_payments fp
                WHERE fp.folio_id = r.folio_id
                  AND fp.status IN ('CAPTURED', 'PARTIALLY_REFUNDED')
                  AND (fp.kind = 'ROOM'
                       OR (fp.kind = 'INCIDENT_CHARGE'
                           AND NOT EXISTS (SELECT 1 FROM incident_charge_requests icr WHERE icr.folio_payment_id = fp.id)))
            ), 0)
            """)
    List<Reservation> findUnsettledWalkIn();

    @Query("SELECT EXISTS(SELECT 1 FROM reservations WHERE folio_id = :folioId AND id != :excludingReservationId AND status IN ('CONFIRMED', 'CHECKED_IN'))")
    boolean existsOtherActiveByFolioId(@Param("folioId") int folioId,
                                       @Param("excludingReservationId") int excludingReservationId);
}
