package com.seatbooker.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "seat_inventory")
public class SeatInventory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false)
    private Long eventId;

    @Column(name = "seat_code", nullable = false, length = 32)
    private String seatCode;

    @Column(name = "price_cents", nullable = false)
    private long priceCents;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SeatState state = SeatState.AVAILABLE;

    @Column(name = "hold_token")
    private UUID holdToken;

    @Column(name = "held_by_user_id")
    private Long heldByUserId;

    @Column(name = "hold_expires_at")
    private Instant holdExpiresAt;

    @Column(name = "booked_booking_id")
    private Long bookedBookingId;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected SeatInventory() {}

    public void hold(UUID holdToken, long userId, Instant expiresAt) {
        this.state = SeatState.HELD;
        this.holdToken = holdToken;
        this.heldByUserId = userId;
        this.holdExpiresAt = expiresAt;
        this.updatedAt = Instant.now();
    }

    public void confirmBooking(long bookingId) {
        this.state = SeatState.BOOKED;
        this.bookedBookingId = bookingId;
        this.holdToken = null;
        this.heldByUserId = null;
        this.holdExpiresAt = null;
        this.updatedAt = Instant.now();
    }

    public void releaseHold() {
        this.state = SeatState.AVAILABLE;
        this.holdToken = null;
        this.heldByUserId = null;
        this.holdExpiresAt = null;
        this.bookedBookingId = null;
        this.updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public Long getEventId() { return eventId; }
    public String getSeatCode() { return seatCode; }
    public long getPriceCents() { return priceCents; }
    public SeatState getState() { return state; }
    public UUID getHoldToken() { return holdToken; }
    public Long getHeldByUserId() { return heldByUserId; }
    public Instant getHoldExpiresAt() { return holdExpiresAt; }
    public Long getBookedBookingId() { return bookedBookingId; }
    public long getVersion() { return version; }
    public Instant getUpdatedAt() { return updatedAt; }
}
