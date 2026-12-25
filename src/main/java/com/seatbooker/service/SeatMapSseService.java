package com.seatbooker.service;

import com.seatbooker.domain.SeatState;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Service
public class SeatMapSseService {

    public record SeatDiffEvent(Long eventId, Long seatId, String seatCode, SeatState toState, String reason, Instant occurredAt) {}

    private final Map<Long, List<SseEmitter>> emittersByEvent = new ConcurrentHashMap<>();

    public SseEmitter subscribe(Long eventId) {
        SseEmitter emitter = new SseEmitter(0L); // no timeout; client reconnects as needed
        List<SseEmitter> emitters = emittersByEvent.computeIfAbsent(eventId, k -> new CopyOnWriteArrayList<>());
        emitters.add(emitter);

        Runnable cleanup = () -> emitters.remove(emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());

        try {
            emitter.send(SseEmitter.event().name("connected").data(Map.of("eventId", eventId)));
        } catch (IOException e) {
            emitters.remove(emitter);
        }
        return emitter;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSeatStateChanged(SeatDiffEvent diff) {
        List<SseEmitter> emitters = emittersByEvent.get(diff.eventId());
        if (emitters == null || emitters.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name("seat-update").data(diff));
            } catch (IOException ex) {
                emitters.remove(emitter);
            }
        }
    }
}
