package com.seatbooker.controller;

import com.seatbooker.dto.BookingDtos.AuditEventView;
import com.seatbooker.dto.BookingDtos.TelemetryStatusView;
import com.seatbooker.service.SeatBookingService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/telemetry")
public class TelemetryController {

    private final SeatBookingService bookingService;

    public TelemetryController(SeatBookingService bookingService) {
        this.bookingService = bookingService;
    }

    @GetMapping("/status")
    public TelemetryStatusView status() {
        return bookingService.getTelemetryStatus();
    }

    @GetMapping("/audit-events")
    public List<AuditEventView> recentAuditEvents(
            @RequestParam(required = false) Long eventId,
            @RequestParam(defaultValue = "0") long afterId) {
        return bookingService.getAuditEvents(eventId, afterId);
    }
}
