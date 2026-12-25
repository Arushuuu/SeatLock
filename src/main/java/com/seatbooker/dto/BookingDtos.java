package com.seatbooker.dto;

import com.seatbooker.domain.BookingStatus;
import com.seatbooker.domain.PaymentStatus;
import com.seatbooker.domain.SeatState;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class BookingDtos {

    private BookingDtos() {}

    public record EventSummary(
            Long id,
            String name,
            Instant startsAt,
            String category,
            String venue,
            String city,
            String description,
            int durationMins,
            String posterUrl,
            String badge,
            boolean queueEnabled,
            long availableSeats,
            long totalSeats,
            long minPriceCents
    ) {}

    public record SeatView(
            Long id,
            String seatCode,
            long priceCents,
            SeatState state,
            Instant holdExpiresAt,
            Long heldByUserId,
            long version
    ) {}

    public record HoldSeatsRequest(
            @NotNull Long userId,
            @NotEmpty List<Long> seatIds,
            Boolean allowSingleGap,
            String lockMode // PESSIMISTIC | OPTIMISTIC
    ) {
        public HoldSeatsRequest(Long userId, List<Long> seatIds) {
            this(userId, seatIds, true, "PESSIMISTIC");
        }
    }

    public record AdjacentHoldRequest(
            @NotNull Long userId,
            @Min(1) @Max(6) int count,
            String rowPrefix,
            String lockMode
    ) {}

    public record HoldSeatsResponse(
            Long bookingId,
            Long eventId,
            UUID holdToken,
            BookingStatus status,
            long totalCents,
            Instant expiresAt,
            List<Long> seatIds,
            List<String> seatCodes,
            String lockModeUsed,
            long redisTtlSeconds,
            String storageBackend
    ) {}

    public record CheckoutRequest(
            @NotNull Long userId,
            @NotNull UUID holdToken
    ) {}

    public record CheckoutResponse(
            Long bookingId,
            Long paymentAttemptId,
            String providerIntentId,
            PaymentStatus paymentStatus,
            long amountCents,
            boolean idempotentReplay,
            String idempotencyKey
    ) {}

    public record PaymentWebhookRequest(
            @NotNull String providerEventId,
            @NotNull String eventType, // payment.succeeded | payment.failed
            @NotNull Long bookingId,
            String providerIntentId
    ) {}

    public record WebhookResponse(
            String providerEventId,
            String outcome,
            BookingStatus bookingStatus,
            String message
    ) {}

    public record BookingDetailView(
            Long bookingId,
            Long eventId,
            String eventName,
            Long userId,
            UUID holdToken,
            BookingStatus status,
            long totalCents,
            Instant expiresAt,
            List<String> seatCodes,
            List<Long> seatIds,
            String suggestedSeatCode,
            Long suggestedSeatId
    ) {}

    public record RescueResponse(
            Long bookingId,
            BookingStatus status,
            String action,
            List<String> seatCodes,
            String message
    ) {}

    public record QueueStatusResponse(
            String token,
            Long eventId,
            String status, // WAITING | ADMITTED
            int position,
            int totalInQueue,
            int estimatedWaitSeconds,
            long admissionTtlSeconds
    ) {}

    public record AuditEventView(
            Long id,
            Long eventId,
            Long seatId,
            String seatCode,
            String fromState,
            String toState,
            String reason,
            Instant occurredAt
    ) {}

    public record TelemetryStatusView(
            String redisStatus, // UP | FALLBACK_POSTGRES
            String databaseStatus,
            long dbHoldTtlSeconds,
            long redisHoldTtlSeconds,
            String defaultLockMode,
            long totalBookings,
            long activeHolds,
            long reconciliationQueueCount
    ) {}

    public record BookingTtlView(
            Long bookingId,
            BookingStatus status,
            long secondsRemaining,
            long redisTtlRemaining,
            String storageBackend
    ) {}
}
