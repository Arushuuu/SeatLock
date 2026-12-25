package com.seatbooker.repository;

import com.seatbooker.domain.SeatInventory;
import com.seatbooker.domain.SeatState;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface SeatInventoryRepository extends JpaRepository<SeatInventory, Long> {

    List<SeatInventory> findByEventIdOrderBySeatCodeAsc(Long eventId);

    List<SeatInventory> findByEventIdAndIdInOrderByIdAsc(Long eventId, List<Long> seatIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM SeatInventory s WHERE s.eventId = :eventId AND s.id IN :seatIds ORDER BY s.id ASC")
    List<SeatInventory> findAllForUpdate(@Param("eventId") Long eventId, @Param("seatIds") List<Long> seatIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM SeatInventory s WHERE s.id IN :seatIds ORDER BY s.id ASC")
    List<SeatInventory> findAllByIdForUpdate(@Param("seatIds") List<Long> seatIds);

    List<SeatInventory> findByStateAndHoldExpiresAtBefore(SeatState state, Instant cutoff);

    long countByEventIdAndState(Long eventId, SeatState state);

    long countByState(SeatState state);
}
