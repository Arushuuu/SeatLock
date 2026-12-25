package com.seatbooker.service;

import com.seatbooker.dto.BookingDtos.QueueStatusResponse;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Transparent virtual waiting room for flash-sale / high-demand events.
 * Uses a deterministic fast-advancing queue so users see their exact position and countdown
 * instead of a frozen spinner.
 */
@Service
public class VirtualQueueService {

    private static final int ADVANCE_SECONDS_PER_SLOT = 2;
    private static final long ADMISSION_TTL_SECONDS = 300;

    private record QueueEntry(String token, Long eventId, int initialPosition, Instant joinedAt, Instant admittedAt) {}

    private final Map<Long, Deque<String>> queuesByEvent = new ConcurrentHashMap<>();
    private final Map<String, QueueEntry> entriesByToken = new ConcurrentHashMap<>();

    public QueueStatusResponse joinQueue(Long eventId, boolean fastTrack) {
        String token = "q_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Instant now = Instant.now();
        int initialPos = fastTrack ? 1 : 3;
        QueueEntry entry = new QueueEntry(token, eventId, initialPos, now, null);
        queuesByEvent.computeIfAbsent(eventId, k -> new ConcurrentLinkedDeque<>()).addLast(token);
        entriesByToken.put(token, entry);
        return buildStatus(entry, now);
    }

    public QueueStatusResponse getStatus(Long eventId, String token) {
        QueueEntry entry = entriesByToken.get(token);
        if (entry == null || !entry.eventId().equals(eventId)) {
            return joinQueue(eventId, true);
        }
        return buildStatus(entry, Instant.now());
    }

    private QueueStatusResponse buildStatus(QueueEntry entry, Instant now) {
        long elapsed = Math.max(0, Duration.between(entry.joinedAt(), now).toSeconds());
        int advanced = (int) (elapsed / ADVANCE_SECONDS_PER_SLOT);
        int position = Math.max(0, entry.initialPosition() - advanced);
        boolean admitted = position == 0;
        int waitSeconds = admitted ? 0 : Math.max(1, (position * ADVANCE_SECONDS_PER_SLOT) - (int) (elapsed % ADVANCE_SECONDS_PER_SLOT));
        int totalInQueue = Math.max(position, queuesByEvent.getOrDefault(entry.eventId(), new ConcurrentLinkedDeque<>()).size());

        return new QueueStatusResponse(
                entry.token(),
                entry.eventId(),
                admitted ? "ADMITTED" : "WAITING",
                position,
                Math.max(1, totalInQueue),
                waitSeconds,
                admitted ? ADMISSION_TTL_SECONDS : 0
        );
    }
}
