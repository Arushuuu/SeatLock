package com.seatbooker.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;

@Entity
@Table(name = "webhook_events")
public class WebhookEvent {

    @Id
    @Column(name = "provider_event_id", length = 128)
    private String providerEventId;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private String payload;

    @Column(name = "processed_at")
    private Instant processedAt;

    @Column(length = 32)
    private String outcome;

    protected WebhookEvent() {}

    public WebhookEvent(String providerEventId, String eventType, String payload, String outcome) {
        this.providerEventId = providerEventId;
        this.eventType = eventType;
        this.payload = payload;
        this.outcome = outcome;
        this.processedAt = Instant.now();
    }

    public String getProviderEventId() { return providerEventId; }
    public String getEventType() { return eventType; }
    public String getPayload() { return payload; }
    public Instant getProcessedAt() { return processedAt; }
    public String getOutcome() { return outcome; }
}
