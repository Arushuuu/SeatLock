package com.seatbooker.repository;

import com.seatbooker.domain.SeatStateEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SeatStateEventRepository extends JpaRepository<SeatStateEvent, Long> {
    List<SeatStateEvent> findByEventIdAndIdGreaterThanOrderByIdAsc(Long eventId, Long afterId);
    List<SeatStateEvent> findTop50ByEventIdOrderByIdDesc(Long eventId);
    List<SeatStateEvent> findTop50ByOrderByIdDesc();
}
