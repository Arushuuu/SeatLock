package com.seatbooker.controller;

import com.seatbooker.dto.BookingDtos.*;
import com.seatbooker.service.SeatBookingService;
import com.seatbooker.service.SeatMapSseService;
import com.seatbooker.service.VirtualQueueService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@RestController
@RequestMapping("/api/events")
public class EventController {

    private final SeatBookingService bookingService;
    private final SeatMapSseService sseService;
    private final VirtualQueueService queueService;

    public EventController(
            SeatBookingService bookingService,
            SeatMapSseService sseService,
            VirtualQueueService queueService) {
        this.bookingService = bookingService;
        this.sseService = sseService;
        this.queueService = queueService;
    }

    @GetMapping
    public List<EventSummary> listEvents() {
        return bookingService.listEvents();
    }

    @GetMapping("/{eventId}/seats")
    public List<SeatView> getSeatMap(@PathVariable Long eventId) {
        return bookingService.getSeatMap(eventId);
    }

    @GetMapping(value = "/{eventId}/seats/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamSeatMap(@PathVariable Long eventId, jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        return sseService.subscribe(eventId);
    }

    @PostMapping("/{eventId}/holds")
    @ResponseStatus(HttpStatus.CREATED)
    public HoldSeatsResponse holdSeats(
            @PathVariable Long eventId,
            @Valid @RequestBody HoldSeatsRequest request) {
        return bookingService.holdSeats(eventId, request);
    }

    @PostMapping("/{eventId}/holds/adjacent")
    @ResponseStatus(HttpStatus.CREATED)
    public HoldSeatsResponse holdAdjacentSeats(
            @PathVariable Long eventId,
            @Valid @RequestBody AdjacentHoldRequest request) {
        return bookingService.holdAdjacentSeats(eventId, request);
    }

    @GetMapping("/{eventId}/audit-events")
    public List<AuditEventView> getAuditEvents(
            @PathVariable Long eventId,
            @RequestParam(defaultValue = "0") long afterId) {
        return bookingService.getAuditEvents(eventId, afterId);
    }

    @PostMapping("/{eventId}/queue/join")
    public QueueStatusResponse joinQueue(
            @PathVariable Long eventId,
            @RequestParam(defaultValue = "false") boolean fastTrack) {
        return queueService.joinQueue(eventId, fastTrack);
    }

    @GetMapping("/{eventId}/queue/status")
    public QueueStatusResponse getQueueStatus(
            @PathVariable Long eventId,
            @RequestParam String token) {
        return queueService.getStatus(eventId, token);
    }
}
