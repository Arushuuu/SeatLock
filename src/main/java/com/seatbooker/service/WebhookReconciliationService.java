package com.seatbooker.service;

import com.seatbooker.domain.*;
import com.seatbooker.dto.BookingDtos.PaymentWebhookRequest;
import com.seatbooker.dto.BookingDtos.RescueResponse;
import com.seatbooker.dto.BookingDtos.WebhookResponse;
import com.seatbooker.exception.BookingException;
import com.seatbooker.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class WebhookReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(WebhookReconciliationService.class);

    private final WebhookEventRepository webhookEventRepository;
    private final BookingRepository bookingRepository;
    private final BookingItemRepository bookingItemRepository;
    private final SeatInventoryRepository seatRepository;
    private final PaymentAttemptRepository paymentAttemptRepository;
    private final SeatStateEventRepository seatStateEventRepository;
    private final RedisSeatHoldService redisSeatHoldService;
    private final SeatBookingService seatBookingService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    public WebhookReconciliationService(
            WebhookEventRepository webhookEventRepository,
            BookingRepository bookingRepository,
            BookingItemRepository bookingItemRepository,
            SeatInventoryRepository seatRepository,
            PaymentAttemptRepository paymentAttemptRepository,
            SeatStateEventRepository seatStateEventRepository,
            RedisSeatHoldService redisSeatHoldService,
            SeatBookingService seatBookingService,
            ApplicationEventPublisher eventPublisher,
            ObjectMapper objectMapper) {
        this.webhookEventRepository = webhookEventRepository;
        this.bookingRepository = bookingRepository;
        this.bookingItemRepository = bookingItemRepository;
        this.seatRepository = seatRepository;
        this.paymentAttemptRepository = paymentAttemptRepository;
        this.seatStateEventRepository = seatStateEventRepository;
        this.redisSeatHoldService = redisSeatHoldService;
        this.seatBookingService = seatBookingService;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public WebhookResponse handlePaymentWebhook(PaymentWebhookRequest request) {
        Optional<WebhookEvent> existing = webhookEventRepository.findById(request.providerEventId());
        if (existing.isPresent()) {
            Booking booking = bookingRepository.findById(request.bookingId()).orElse(null);
            return new WebhookResponse(
                    request.providerEventId(),
                    "DUPLICATE",
                    booking != null ? booking.getStatus() : null,
                    "Duplicate webhook ignored safely.");
        }

        Booking booking = bookingRepository.findByIdForUpdate(request.bookingId())
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found: " + request.bookingId()));

        String rawPayload = objectMapper.writeValueAsString(request);
        Instant now = Instant.now();

        if ("payment.succeeded".equalsIgnoreCase(request.eventType())) {
            paymentAttemptRepository.findTopByBookingIdOrderByIdDesc(booking.getId())
                    .ifPresent(attempt -> attempt.markStatus(PaymentStatus.SUCCEEDED));

            if (booking.getStatus() == BookingStatus.PENDING_PAYMENT) {
                List<BookingItem> items = bookingItemRepository.findByBookingId(booking.getId());
                List<Long> seatIds = items.stream().map(BookingItem::getSeatId).sorted().toList();
                List<SeatInventory> seats = seatRepository.findAllByIdForUpdate(seatIds);

                boolean allHeldByThisBooking = seats.stream().allMatch(s ->
                        s.getState() == SeatState.HELD && booking.getHoldToken().equals(s.getHoldToken()));

                if (!allHeldByThisBooking) {
                    booking.setStatus(BookingStatus.NEEDS_RECONCILIATION);
                    webhookEventRepository.save(new WebhookEvent(request.providerEventId(), request.eventType(), rawPayload, "RECONCILE_QUEUED"));
                    return new WebhookResponse(request.providerEventId(), "RECONCILE_QUEUED", booking.getStatus(),
                            "Seat hold was lost before payment settled. Queued for rescue.");
                }

                for (SeatInventory seat : seats) {
                    seat.confirmBooking(booking.getId());
                    seatStateEventRepository.save(new SeatStateEvent(booking.getEventId(), seat.getId(), SeatState.HELD, SeatState.BOOKED, "BOOKED"));
                    eventPublisher.publishEvent(new SeatMapSseService.SeatDiffEvent(
                            booking.getEventId(), seat.getId(), seat.getSeatCode(), SeatState.BOOKED, "BOOKED", now));
                }

                booking.setStatus(BookingStatus.CONFIRMED);
                redisSeatHoldService.releaseHolds(booking.getEventId(), seatIds);
                webhookEventRepository.save(new WebhookEvent(request.providerEventId(), request.eventType(), rawPayload, "APPLIED"));
                return new WebhookResponse(request.providerEventId(), "APPLIED", booking.getStatus(), "Booking confirmed!");

            } else if (booking.getStatus() == BookingStatus.EXPIRED) {
                booking.setStatus(BookingStatus.NEEDS_RECONCILIATION);
                log.warn("Late payment.succeeded webhook for expired booking {}; marked NEEDS_RECONCILIATION", booking.getId());
                webhookEventRepository.save(new WebhookEvent(request.providerEventId(), request.eventType(), rawPayload, "RECONCILE_QUEUED"));
                return new WebhookResponse(request.providerEventId(), "RECONCILE_QUEUED", booking.getStatus(),
                        "Payment received late after hold expiry. Ready for auto-switch or instant refund.");
            } else {
                webhookEventRepository.save(new WebhookEvent(request.providerEventId(), request.eventType(), rawPayload, "APPLIED"));
                return new WebhookResponse(request.providerEventId(), "APPLIED", booking.getStatus(), "No state change required.");
            }
        }

        if ("payment.failed".equalsIgnoreCase(request.eventType())) {
            paymentAttemptRepository.findTopByBookingIdOrderByIdDesc(booking.getId())
                    .ifPresent(attempt -> attempt.markStatus(PaymentStatus.FAILED));

            if (booking.getStatus() == BookingStatus.PENDING_PAYMENT) {
                releaseExpiredOrFailedBooking(booking, "PAYMENT_FAILED", now);
            }
            webhookEventRepository.save(new WebhookEvent(request.providerEventId(), request.eventType(), rawPayload, "APPLIED"));
            return new WebhookResponse(request.providerEventId(), "APPLIED", booking.getStatus(), "Payment failed; hold released.");
        }

        throw new BookingException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_WEBHOOK_EVENT", "Unsupported eventType: " + request.eventType());
    }

    @Transactional
    public RescueResponse autoSwitchSeat(Long bookingId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found: " + bookingId));

        if (booking.getStatus() != BookingStatus.NEEDS_RECONCILIATION) {
            throw new BookingException(HttpStatus.CONFLICT, "NOT_RECONCILABLE",
                    "Booking must be in NEEDS_RECONCILIATION state (current: " + booking.getStatus() + ").");
        }

        List<BookingItem> oldItems = bookingItemRepository.findByBookingId(bookingId);
        List<SeatInventory> oldSeats = seatRepository.findAllById(oldItems.stream().map(BookingItem::getSeatId).toList());
        for (BookingItem old : oldItems) {
            old.deactivate();
        }

        List<String> reassignedCodes = new ArrayList<>();
        Instant now = Instant.now();

        for (SeatInventory oldSeat : oldSeats) {
            SeatInventory candidate = seatBookingService.findNearestAvailableSeat(booking.getEventId(), oldSeat.getSeatCode());
            if (candidate == null) {
                throw new BookingException(HttpStatus.CONFLICT, "NO_ALTERNATIVE_SEAT",
                        "No alternative seats remain for this event. Please choose instant refund.");
            }
            List<SeatInventory> locked = seatRepository.findAllByIdForUpdate(List.of(candidate.getId()));
            SeatInventory target = locked.getFirst();
            if (target.getState() != SeatState.AVAILABLE) {
                throw new BookingException(HttpStatus.CONFLICT, "ALTERNATIVE_TAKEN", "Alternative seat was just taken. Please retry.");
            }
            target.confirmBooking(booking.getId());
            bookingItemRepository.save(new BookingItem(booking.getId(), target.getId(), target.getPriceCents()));
            seatStateEventRepository.save(new SeatStateEvent(
                    booking.getEventId(), target.getId(), SeatState.AVAILABLE, SeatState.BOOKED, "LATE_PAYMENT_RESCUE_SWITCH"));
            eventPublisher.publishEvent(new SeatMapSseService.SeatDiffEvent(
                    booking.getEventId(), target.getId(), target.getSeatCode(), SeatState.BOOKED, "LATE_PAYMENT_RESCUE_SWITCH", now));
            reassignedCodes.add(target.getSeatCode());
        }

        booking.setStatus(BookingStatus.CONFIRMED);
        return new RescueResponse(
                booking.getId(),
                booking.getStatus(),
                "AUTO_SWITCHED",
                reassignedCodes,
                "Rescued! Assigned nearest available seat(s): " + String.join(", ", reassignedCodes));
    }

    @Transactional
    public RescueResponse instantRefund(Long bookingId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found: " + bookingId));

        if (booking.getStatus() != BookingStatus.NEEDS_RECONCILIATION) {
            throw new BookingException(HttpStatus.CONFLICT, "NOT_RECONCILABLE",
                    "Booking must be in NEEDS_RECONCILIATION state (current: " + booking.getStatus() + ").");
        }

        List<BookingItem> items = bookingItemRepository.findByBookingId(bookingId);
        for (BookingItem item : items) {
            item.deactivate();
        }
        booking.setStatus(BookingStatus.CANCELLED);
        String refundRef = "rfnd_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);

        return new RescueResponse(
                booking.getId(),
                booking.getStatus(),
                "REFUNDED",
                List.of(),
                "Instant refund initiated (" + refundRef + "). Amount will return to source shortly.");
    }

    @Transactional
    public void forceExpireBooking(Long bookingId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found: " + bookingId));
        if (booking.getStatus() == BookingStatus.PENDING_PAYMENT) {
            releaseExpiredOrFailedBooking(booking, "CHAOS_FORCE_EXPIRED", Instant.now());
        }
    }

    @Scheduled(fixedDelayString = "${seatbooker.reconciler.sweep-interval-ms:15000}")
    @Transactional
    public int sweepExpiredHolds() {
        Instant now = Instant.now();
        List<Booking> expiredBookings = bookingRepository.findByStatusAndExpiresAtBefore(BookingStatus.PENDING_PAYMENT, now);
        for (Booking booking : expiredBookings) {
            releaseExpiredOrFailedBooking(booking, "HOLD_EXPIRED", now);
        }
        return expiredBookings.size();
    }

    private void releaseExpiredOrFailedBooking(Booking booking, String reason, Instant now) {
        List<BookingItem> items = bookingItemRepository.findByBookingId(booking.getId());
        List<Long> seatIds = items.stream().map(BookingItem::getSeatId).sorted().toList();
        List<SeatInventory> seats = seatRepository.findAllByIdForUpdate(seatIds);

        for (BookingItem item : items) {
            item.deactivate();
        }
        for (SeatInventory seat : seats) {
            if (seat.getState() == SeatState.HELD && booking.getHoldToken().equals(seat.getHoldToken())) {
                seat.releaseHold();
                seatStateEventRepository.save(new SeatStateEvent(booking.getEventId(), seat.getId(), SeatState.HELD, SeatState.AVAILABLE, reason));
                eventPublisher.publishEvent(new SeatMapSseService.SeatDiffEvent(
                        booking.getEventId(), seat.getId(), seat.getSeatCode(), SeatState.AVAILABLE, reason, now));
            }
        }
        booking.setStatus(BookingStatus.EXPIRED);
        redisSeatHoldService.releaseHolds(booking.getEventId(), seatIds);
    }
}
