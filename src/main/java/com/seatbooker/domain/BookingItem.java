package com.seatbooker.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "booking_items")
public class BookingItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "booking_id", nullable = false)
    private Long bookingId;

    @Column(name = "seat_id", nullable = false)
    private Long seatId;

    @Column(name = "price_cents", nullable = false)
    private long priceCents;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    protected BookingItem() {}

    public BookingItem(Long bookingId, Long seatId, long priceCents) {
        this.bookingId = bookingId;
        this.seatId = seatId;
        this.priceCents = priceCents;
    }

    public void deactivate() {
        this.active = false;
    }

    public Long getId() { return id; }
    public Long getBookingId() { return bookingId; }
    public Long getSeatId() { return seatId; }
    public long getPriceCents() { return priceCents; }
    public boolean isActive() { return active; }
}
