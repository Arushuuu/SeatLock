package com.seatbooker;

import com.seatbooker.domain.BookingStatus;
import com.seatbooker.domain.SeatState;
import com.seatbooker.dto.BookingDtos.*;
import com.seatbooker.exception.BookingException;
import com.seatbooker.repository.BookingRepository;
import com.seatbooker.repository.SeatInventoryRepository;
import com.seatbooker.service.SeatBookingService;
import com.seatbooker.service.WebhookReconciliationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Testcontainers
class SeatBookingIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:18");

    @Autowired
    private SeatBookingService bookingService;

    @Autowired
    private WebhookReconciliationService reconciliationService;

    @Autowired
    private SeatInventoryRepository seatRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void concurrentHoldRequestsPreventDoubleBooking() throws Exception {
        Long eventId = bookingService.listEvents().getFirst().id();
        Long seatA1 = bookingService.getSeatMap(eventId).stream()
                .filter(s -> s.seatCode().equals("A1"))
                .findFirst()
                .orElseThrow()
                .id();

        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();

        List<Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final long userId = 100L + i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    bookingService.holdSeats(eventId, new HoldSeatsRequest(userId, List.of(seatA1)));
                    successes.incrementAndGet();
                } catch (BookingException ex) {
                    conflicts.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }

        ready.await();
        start.countDown();
        for (Future<?> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertThat(successes.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(threads - 1);
        assertThat(seatRepository.findById(seatA1).orElseThrow().getState()).isEqualTo(SeatState.HELD);
    }

    @Test
    void idempotentCheckoutAndWebhookConfirmationFlow() {
        Long eventId = bookingService.listEvents().getFirst().id();
        Long seatB1 = bookingService.getSeatMap(eventId).stream()
                .filter(s -> s.seatCode().equals("B1"))
                .findFirst()
                .orElseThrow()
                .id();

        HoldSeatsResponse hold = bookingService.holdSeats(eventId, new HoldSeatsRequest(201L, List.of(seatB1)));
        String idempKey = "idem-" + UUID.randomUUID();

        CheckoutResponse first = bookingService.checkout(
                hold.bookingId(), idempKey, new CheckoutRequest(201L, hold.holdToken()));
        CheckoutResponse replay = bookingService.checkout(
                hold.bookingId(), idempKey, new CheckoutRequest(201L, hold.holdToken()));

        assertThat(first.idempotentReplay()).isFalse();
        assertThat(replay.idempotentReplay()).isTrue();
        assertThat(replay.paymentAttemptId()).isEqualTo(first.paymentAttemptId());
        assertThat(replay.providerIntentId()).isEqualTo(first.providerIntentId());

        // Different payload with same Idempotency-Key must be rejected
        assertThatThrownBy(() -> bookingService.checkout(
                hold.bookingId(), idempKey, new CheckoutRequest(202L, hold.holdToken())))
                .isInstanceOf(BookingException.class);

        // Webhook confirms booking
        String webhookEventId = "evt_" + UUID.randomUUID();
        WebhookResponse wh1 = reconciliationService.handlePaymentWebhook(
                new PaymentWebhookRequest(webhookEventId, "payment.succeeded", hold.bookingId(), first.providerIntentId()));
        WebhookResponse whDup = reconciliationService.handlePaymentWebhook(
                new PaymentWebhookRequest(webhookEventId, "payment.succeeded", hold.bookingId(), first.providerIntentId()));

        assertThat(wh1.outcome()).isEqualTo("APPLIED");
        assertThat(wh1.bookingStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(whDup.outcome()).isEqualTo("DUPLICATE");
        assertThat(seatRepository.findById(seatB1).orElseThrow().getState()).isEqualTo(SeatState.BOOKED);
    }

    @Test
    void lateWebhookAfterExpiryFlagsNeedsReconciliationWithoutOverwritingNewBooking() {
        Long eventId = bookingService.listEvents().getFirst().id();
        Long vip1 = bookingService.getSeatMap(eventId).stream()
                .filter(s -> s.seatCode().equals("VIP-1"))
                .findFirst()
                .orElseThrow()
                .id();

        // User 301 holds VIP-1 and initiates checkout
        HoldSeatsResponse hold1 = bookingService.holdSeats(eventId, new HoldSeatsRequest(301L, List.of(vip1)));
        CheckoutResponse checkout1 = bookingService.checkout(
                hold1.bookingId(), "idem-" + UUID.randomUUID(), new CheckoutRequest(301L, hold1.holdToken()));

        // Force-expire User 301's hold and run the scheduled sweeper
        jdbcTemplate.update("UPDATE bookings SET expires_at = NOW() - INTERVAL '1 minute' WHERE id = ?", hold1.bookingId());
        int swept = reconciliationService.sweepExpiredHolds();
        assertThat(swept).isGreaterThanOrEqualTo(1);
        assertThat(seatRepository.findById(vip1).orElseThrow().getState()).isEqualTo(SeatState.AVAILABLE);

        // User 302 acquires and books VIP-1
        HoldSeatsResponse hold2 = bookingService.holdSeats(eventId, new HoldSeatsRequest(302L, List.of(vip1)));
        reconciliationService.handlePaymentWebhook(
                new PaymentWebhookRequest("evt_" + UUID.randomUUID(), "payment.succeeded", hold2.bookingId(), "pi_user2"));
        assertThat(seatRepository.findById(vip1).orElseThrow().getState()).isEqualTo(SeatState.BOOKED);

        // Late webhook arrives for User 301's expired booking
        WebhookResponse lateWh = reconciliationService.handlePaymentWebhook(
                new PaymentWebhookRequest("evt_" + UUID.randomUUID(), "payment.succeeded", hold1.bookingId(), checkout1.providerIntentId()));

        assertThat(lateWh.outcome()).isEqualTo("RECONCILE_QUEUED");
        assertThat(lateWh.bookingStatus()).isEqualTo(BookingStatus.NEEDS_RECONCILIATION);
        // User 302's confirmed seat is untouched!
        assertThat(seatRepository.findById(vip1).orElseThrow().getBookedBookingId()).isEqualTo(hold2.bookingId());
        assertThat(bookingRepository.findById(hold2.bookingId()).orElseThrow().getStatus()).isEqualTo(BookingStatus.CONFIRMED);
    }
}
