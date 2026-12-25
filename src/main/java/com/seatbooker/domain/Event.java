package com.seatbooker.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "events")
public class Event {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(nullable = false, length = 40)
    private String category = "CONCERTS";

    @Column(nullable = false, length = 160)
    private String venue = "Main Arena";

    @Column(nullable = false, length = 80)
    private String city = "Bengaluru";

    @Column(nullable = false)
    private String description = "";

    @Column(name = "duration_mins", nullable = false)
    private int durationMins = 120;

    @Column(name = "poster_url", nullable = false, length = 255)
    private String posterUrl = "/images/concert.jpg";

    @Column(length = 40)
    private String badge;

    @Column(name = "queue_enabled", nullable = false)
    private boolean queueEnabled;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected Event() {}

    public Event(String name, Instant startsAt) {
        this.name = name;
        this.startsAt = startsAt;
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public Instant getStartsAt() { return startsAt; }
    public String getCategory() { return category; }
    public String getVenue() { return venue; }
    public String getCity() { return city; }
    public String getDescription() { return description; }
    public int getDurationMins() { return durationMins; }
    public String getPosterUrl() { return posterUrl; }
    public String getBadge() { return badge; }
    public boolean isQueueEnabled() { return queueEnabled; }
    public Instant getCreatedAt() { return createdAt; }
}
