package com.seatbooker.controller;

import com.seatbooker.dto.BookingDtos.BookingDetailView;
import com.seatbooker.service.SeatBookingService;
import com.seatbooker.service.WebhookReconciliationService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Demo-mode endpoints backing the SeatLock Chaos / Debug Lab drawer.
 */
@RestController
@RequestMapping("/api/chaos")
public class ChaosController {

    private final WebhookReconciliationService reconciliationService;
    private final SeatBookingService bookingService;

    public ChaosController(
            WebhookReconciliationService reconciliationService,
            SeatBookingService bookingService) {
        this.reconciliationService = reconciliationService;
        this.bookingService = bookingService;
    }

    @PostMapping("/bookings/{bookingId}/expire")
    public BookingDetailView forceExpire(@PathVariable Long bookingId) {
        reconciliationService.forceExpireBooking(bookingId);
        return bookingService.getBookingDetail(bookingId);
    }

    @PostMapping("/sweep")
    public Map<String, Integer> triggerSweep() {
        int swept = reconciliationService.sweepExpiredHolds();
        return Map.of("sweptCount", swept);
    }
}
