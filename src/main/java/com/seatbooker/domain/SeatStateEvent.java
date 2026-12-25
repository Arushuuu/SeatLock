package com.seatbooker.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "seat_state_events")
public class SeatStateEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false)
    private Long eventId;

    @Column(name = "seat_id", nullable = false)
    private Long seatId;

    @Column(name = "from_state", length = 20)
    private String fromState;

    @Column(name = "to_state", nullable = false, length = 20)
    private String toState;

    @Column(nullable = false, length = 64)
    private String reason;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt = Instant.now();

    protected SeatStateEvent() {}

    public SeatStateEvent(Long eventId, Long seatId, SeatState fromState, SeatState toState, String reason) {
        this.eventId = eventId;
        this.seatId = seatId;
        this.fromState = fromState != null ? fromState.name() : null;
        this.toState = toState.name();
        this.reason = reason;
    }

    public Long getId() { return id; }
    public Long getEventId() { return eventId; }
    public Long getSeatId() { return seatId; }
    public String getFromState() { return fromState; }
    public String getToState() { return toState; }
    public String getReason() { return reason; }
    public Instant getOccurredAt() { return occurredAt; }
}
