package com.seatbooker.repository;

import com.seatbooker.domain.PaymentAttempt;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PaymentAttemptRepository extends JpaRepository<PaymentAttempt, Long> {
    Optional<PaymentAttempt> findTopByBookingIdOrderByIdDesc(Long bookingId);
}
