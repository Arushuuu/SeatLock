package com.seatbooker.controller;

import com.seatbooker.dto.BookingDtos.*;
import com.seatbooker.service.SeatBookingService;
import com.seatbooker.service.WebhookReconciliationService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {

    private final SeatBookingService bookingService;
    private final WebhookReconciliationService reconciliationService;

    public BookingController(
            SeatBookingService bookingService,
            WebhookReconciliationService reconciliationService) {
        this.bookingService = bookingService;
        this.reconciliationService = reconciliationService;
    }

    @GetMapping("/{bookingId}")
    public BookingDetailView getBooking(@PathVariable Long bookingId) {
        return bookingService.getBookingDetail(bookingId);
    }

    @GetMapping("/{bookingId}/ttl")
    public BookingTtlView getBookingTtl(@PathVariable Long bookingId) {
        return bookingService.getBookingTtl(bookingId);
    }

    @PostMapping("/{bookingId}/checkout")
    public CheckoutResponse checkout(
            @PathVariable Long bookingId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CheckoutRequest request) {
        return bookingService.checkout(bookingId, idempotencyKey, request);
    }

    @PostMapping("/{bookingId}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelBooking(
            @PathVariable Long bookingId,
            @RequestParam Long userId) {
        bookingService.cancelBooking(bookingId, userId);
    }

    @PostMapping("/{bookingId}/reconcile/switch")
    public RescueResponse autoSwitchSeat(@PathVariable Long bookingId) {
        return reconciliationService.autoSwitchSeat(bookingId);
    }

    @PostMapping("/{bookingId}/reconcile/refund")
    public RescueResponse instantRefund(@PathVariable Long bookingId) {
        return reconciliationService.instantRefund(bookingId);
    }
}
