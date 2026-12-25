package com.seatbooker.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "payment_attempts")
public class PaymentAttempt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "booking_id", nullable = false)
    private Long bookingId;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "provider_intent_id", length = 128)
    private String providerIntentId;

    @Column(name = "amount_cents", nullable = false)
    private long amountCents;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private PaymentStatus status = PaymentStatus.INITIATED;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected PaymentAttempt() {}

    public PaymentAttempt(Long bookingId, String idempotencyKey, String providerIntentId, long amountCents) {
        this.bookingId = bookingId;
        this.idempotencyKey = idempotencyKey;
        this.providerIntentId = providerIntentId;
        this.amountCents = amountCents;
    }

    public void markStatus(PaymentStatus status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getBookingId() { return bookingId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getProviderIntentId() { return providerIntentId; }
    public long getAmountCents() { return amountCents; }
    public PaymentStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
