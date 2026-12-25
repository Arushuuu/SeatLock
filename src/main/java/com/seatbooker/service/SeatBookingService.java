package com.seatbooker.service;

import com.seatbooker.domain.*;
import com.seatbooker.dto.BookingDtos.*;
import com.seatbooker.exception.BookingException;
import com.seatbooker.repository.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class SeatBookingService {

    private static final Pattern SEAT_CODE_PATTERN = Pattern.compile("^([A-Za-z-]+)(\\d+)$");

    private final EventRepository eventRepository;
    private final SeatInventoryRepository seatRepository;
    private final BookingRepository bookingRepository;
    private final BookingItemRepository bookingItemRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final PaymentAttemptRepository paymentAttemptRepository;
    private final SeatStateEventRepository seatStateEventRepository;
    private final RedisSeatHoldService redisSeatHoldService;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final long dbHoldTtlSeconds;

    public SeatBookingService(
            EventRepository eventRepository,
            SeatInventoryRepository seatRepository,
            BookingRepository bookingRepository,
            BookingItemRepository bookingItemRepository,
            IdempotencyKeyRepository idempotencyKeyRepository,
            PaymentAttemptRepository paymentAttemptRepository,
            SeatStateEventRepository seatStateEventRepository,
            RedisSeatHoldService redisSeatHoldService,
            ApplicationEventPublisher eventPublisher,
            ObjectMapper objectMapper,
            @Value("${seatbooker.hold.db-ttl-seconds:600}") long dbHoldTtlSeconds) {
        this.eventRepository = eventRepository;
        this.seatRepository = seatRepository;
        this.bookingRepository = bookingRepository;
        this.bookingItemRepository = bookingItemRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.paymentAttemptRepository = paymentAttemptRepository;
        this.seatStateEventRepository = seatStateEventRepository;
        this.redisSeatHoldService = redisSeatHoldService;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.dbHoldTtlSeconds = dbHoldTtlSeconds;
    }

    @Transactional(readOnly = true)
    public List<EventSummary> listEvents() {
        return eventRepository.findAll().stream()
                .sorted(Comparator.comparing(Event::getId))
                .map(e -> {
                    List<SeatInventory> seats = seatRepository.findByEventIdOrderBySeatCodeAsc(e.getId());
                    long available = seats.stream().filter(s -> s.getState() == SeatState.AVAILABLE).count();
                    long minPrice = seats.stream().mapToLong(SeatInventory::getPriceCents).min().orElse(0L);
                    return new EventSummary(
                            e.getId(),
                            e.getName(),
                            e.getStartsAt(),
                            e.getCategory(),
                            e.getVenue(),
                            e.getCity(),
                            e.getDescription(),
                            e.getDurationMins(),
                            e.getPosterUrl(),
                            e.getBadge(),
                            e.isQueueEnabled(),
                            available,
                            seats.size(),
                            minPrice);
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public List<SeatView> getSeatMap(Long eventId) {
        if (!eventRepository.existsById(eventId)) {
            throw new BookingException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "Event not found: " + eventId);
        }
        return seatRepository.findByEventIdOrderBySeatCodeAsc(eventId).stream()
                .map(s -> new SeatView(
                        s.getId(),
                        s.getSeatCode(),
                        s.getPriceCents(),
                        s.getState(),
                        s.getHoldExpiresAt(),
                        s.getHeldByUserId(),
                        s.getVersion()))
                .toList();
    }

    @Transactional
    public HoldSeatsResponse holdSeats(Long eventId, HoldSeatsRequest request) {
        if (!eventRepository.existsById(eventId)) {
            throw new BookingException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "Event not found: " + eventId);
        }

        List<Long> sortedSeatIds = request.seatIds().stream().distinct().sorted().toList();
        boolean allowSingleGap = request.allowSingleGap() == null || request.allowSingleGap();
        String lockMode = "OPTIMISTIC".equalsIgnoreCase(request.lockMode()) ? "OPTIMISTIC" : "PESSIMISTIC";

        if (!allowSingleGap) {
            List<SeatInventory> allSeats = seatRepository.findByEventIdOrderBySeatCodeAsc(eventId);
            String gapSeat = findStrandedSingleGap(allSeats, new HashSet<>(sortedSeatIds));
            if (gapSeat != null) {
                throw new BookingException(
                        HttpStatus.CONFLICT,
                        "SEAT_GAP_WARNING",
                        "This selection leaves seat " + gapSeat + " stranded alone. Pick an adjacent seat or disable Gap Guard.");
            }
        }

        UUID holdToken = UUID.randomUUID();
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(dbHoldTtlSeconds);

        boolean redisUp = redisSeatHoldService.isRedisAvailable();
        // Fast-path Redis TTL hold (gracefully falls back to DB lock if Redis is down)
        if (!redisSeatHoldService.tryAcquireHolds(eventId, sortedSeatIds, holdToken)) {
            throw new BookingException(HttpStatus.CONFLICT, "SEAT_ALREADY_HELD", "One or more seats are currently held.");
        }

        try {
            List<SeatInventory> seats = "OPTIMISTIC".equals(lockMode)
                    ? seatRepository.findByEventIdAndIdInOrderByIdAsc(eventId, sortedSeatIds)
                    : seatRepository.findAllForUpdate(eventId, sortedSeatIds);

            if (seats.size() != sortedSeatIds.size()) {
                throw new BookingException(HttpStatus.NOT_FOUND, "SEAT_NOT_FOUND", "One or more seats do not belong to event " + eventId);
            }

            long totalCents = 0L;
            List<String> seatCodes = new ArrayList<>();
            for (SeatInventory seat : seats) {
                boolean isExpiredHold = seat.getState() == SeatState.HELD
                        && seat.getHoldExpiresAt() != null
                        && seat.getHoldExpiresAt().isBefore(now);

                if (seat.getState() != SeatState.AVAILABLE && !isExpiredHold) {
                    throw new BookingException(
                            HttpStatus.CONFLICT,
                            "SEAT_UNAVAILABLE",
                            "Seat " + seat.getSeatCode() + " is currently " + seat.getState());
                }
                totalCents += seat.getPriceCents();
                seatCodes.add(seat.getSeatCode());
            }

            Booking booking = bookingRepository.save(new Booking(eventId, request.userId(), holdToken, totalCents, expiresAt));

            for (SeatInventory seat : seats) {
                SeatState prevState = seat.getState();
                seat.hold(holdToken, request.userId(), expiresAt);
                bookingItemRepository.save(new BookingItem(booking.getId(), seat.getId(), seat.getPriceCents()));
                seatStateEventRepository.save(new SeatStateEvent(eventId, seat.getId(), prevState, SeatState.HELD, "HOLD_ACQUIRED:" + lockMode));
                eventPublisher.publishEvent(new SeatMapSseService.SeatDiffEvent(
                        eventId, seat.getId(), seat.getSeatCode(), SeatState.HELD, "HOLD_ACQUIRED:" + lockMode, now));
            }

            // Force flush so OPTIMISTIC @Version conflicts throw immediately inside try block
            if ("OPTIMISTIC".equals(lockMode)) {
                seatRepository.flush();
            }

            return new HoldSeatsResponse(
                    booking.getId(),
                    eventId,
                    holdToken,
                    booking.getStatus(),
                    totalCents,
                    expiresAt,
                    sortedSeatIds,
                    seatCodes,
                    lockMode,
                    redisUp ? redisSeatHoldService.getConfiguredRedisTtlSeconds() : dbHoldTtlSeconds,
                    redisUp ? "REDIS+POSTGRES" : "POSTGRES_FALLBACK");
        } catch (RuntimeException ex) {
            redisSeatHoldService.releaseHolds(eventId, sortedSeatIds);
            throw ex;
        }
    }

    @Transactional
    public HoldSeatsResponse holdAdjacentSeats(Long eventId, AdjacentHoldRequest request) {
        if (!eventRepository.existsById(eventId)) {
            throw new BookingException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "Event not found: " + eventId);
        }
        List<SeatInventory> allSeats = seatRepository.findByEventIdOrderBySeatCodeAsc(eventId);
        Map<String, List<SeatInventory>> rows = new TreeMap<>();

        for (SeatInventory seat : allSeats) {
            Matcher m = SEAT_CODE_PATTERN.matcher(seat.getSeatCode());
            if (!m.matches()) continue;
            String prefix = m.group(1);
            if (request.rowPrefix() != null && !request.rowPrefix().isBlank()
                    && !prefix.equalsIgnoreCase(request.rowPrefix())) {
                continue;
            }
            rows.computeIfAbsent(prefix, k -> new ArrayList<>()).add(seat);
        }

        List<Long> chosenIds = null;
        for (List<SeatInventory> rowSeats : rows.values()) {
            rowSeats.sort(Comparator.comparingInt(s -> extractSeatNumber(s.getSeatCode())));
            for (int i = 0; i <= rowSeats.size() - request.count(); i++) {
                boolean contiguous = true;
                List<Long> candidate = new ArrayList<>();
                int expectedNum = extractSeatNumber(rowSeats.get(i).getSeatCode());
                for (int j = 0; j < request.count(); j++) {
                    SeatInventory s = rowSeats.get(i + j);
                    if (s.getState() != SeatState.AVAILABLE || extractSeatNumber(s.getSeatCode()) != expectedNum + j) {
                        contiguous = false;
                        break;
                    }
                    candidate.add(s.getId());
                }
                if (contiguous) {
                    chosenIds = candidate;
                    break;
                }
            }
            if (chosenIds != null) break;
        }

        if (chosenIds == null) {
            throw new BookingException(
                    HttpStatus.CONFLICT,
                    "NO_ADJACENT_SEATS",
                    "Could not find " + request.count() + " contiguous available seats in the same row.");
        }

        return holdSeats(eventId, new HoldSeatsRequest(request.userId(), chosenIds, true, request.lockMode()));
    }

    @Transactional(readOnly = true)
    public BookingDetailView getBookingDetail(Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found: " + bookingId));
        Event event = eventRepository.findById(booking.getEventId()).orElse(null);
        List<BookingItem> allItems = bookingItemRepository.findByBookingId(bookingId);
        List<BookingItem> activeItems = allItems.stream().filter(BookingItem::isActive).toList();
        List<BookingItem> displayItems = activeItems.isEmpty() ? allItems : activeItems;
        List<Long> seatIds = displayItems.stream().map(BookingItem::getSeatId).toList();
        List<SeatInventory> seats = seatRepository.findAllById(seatIds);
        List<String> seatCodes = seats.stream().map(SeatInventory::getSeatCode).sorted().toList();

        String suggestedCode = null;
        Long suggestedId = null;
        if (booking.getStatus() == BookingStatus.NEEDS_RECONCILIATION) {
            SeatInventory alt = findNearestAvailableSeat(booking.getEventId(), seats.isEmpty() ? null : seats.getFirst().getSeatCode());
            if (alt != null) {
                suggestedCode = alt.getSeatCode();
                suggestedId = alt.getId();
            }
        }

        return new BookingDetailView(
                booking.getId(),
                booking.getEventId(),
                event != null ? event.getName() : "Event #" + booking.getEventId(),
                booking.getUserId(),
                booking.getHoldToken(),
                booking.getStatus(),
                booking.getTotalCents(),
                booking.getExpiresAt(),
                seatCodes,
                seatIds,
                suggestedCode,
                suggestedId);
    }

    @Transactional(readOnly = true)
    public BookingTtlView getBookingTtl(Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found: " + bookingId));
        long dbRemaining = Math.max(0L, Duration.between(Instant.now(), booking.getExpiresAt()).toSeconds());
        boolean redisUp = redisSeatHoldService.isRedisAvailable();
        long redisRemaining = -1L;
        if (redisUp) {
            List<BookingItem> items = bookingItemRepository.findByBookingId(bookingId);
            if (!items.isEmpty()) {
                redisRemaining = redisSeatHoldService.getTtlSeconds(booking.getEventId(), items.getFirst().getSeatId());
            }
        }
        return new BookingTtlView(
                booking.getId(),
                booking.getStatus(),
                booking.getStatus() == BookingStatus.PENDING_PAYMENT ? dbRemaining : 0L,
                redisRemaining >= 0 ? redisRemaining : dbRemaining,
                redisUp ? "REDIS+POSTGRES" : "POSTGRES_FALLBACK");
    }

    @Transactional
    public CheckoutResponse checkout(Long bookingId, String idempotencyKeyHeader, CheckoutRequest request) {
        if (idempotencyKeyHeader == null || idempotencyKeyHeader.isBlank()) {
            throw new BookingException(HttpStatus.BAD_REQUEST, "MISSING_IDEMPOTENCY_KEY", "Idempotency-Key header is required.");
        }

        String endpoint = "POST:/api/bookings/" + bookingId + "/checkout";
        String requestHash = sha256(bookingId + ":" + request.userId() + ":" + request.holdToken());

        Optional<IdempotencyKey> existingKey = idempotencyKeyRepository.findById(idempotencyKeyHeader);
        if (existingKey.isPresent()) {
            IdempotencyKey key = existingKey.get();
            if (!key.getRequestHash().equals(requestHash)) {
                throw new BookingException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_CONFLICT",
                        "Idempotency-Key was already used with a different request payload.");
            }
            if (key.getResponseBody() != null) {
                CheckoutResponse cached = objectMapper.readValue(key.getResponseBody(), CheckoutResponse.class);
                return new CheckoutResponse(
                        cached.bookingId(),
                        cached.paymentAttemptId(),
                        cached.providerIntentId(),
                        cached.paymentStatus(),
                        cached.amountCents(),
                        true,
                        idempotencyKeyHeader);
            }
        }

        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found: " + bookingId));

        if (!booking.getUserId().equals(request.userId())) {
            throw new BookingException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Booking does not belong to user.");
        }
        if (!booking.getHoldToken().equals(request.holdToken())) {
            throw new BookingException(HttpStatus.CONFLICT, "HOLD_TOKEN_MISMATCH", "Hold token does not match booking.");
        }
        if (booking.getStatus() != BookingStatus.PENDING_PAYMENT) {
            throw new BookingException(HttpStatus.CONFLICT, "INVALID_BOOKING_STATE",
                    "Booking is in state " + booking.getStatus() + " and cannot be checked out.");
        }
        if (booking.getExpiresAt().isBefore(Instant.now())) {
            throw new BookingException(HttpStatus.GONE, "HOLD_EXPIRED", "Seat hold has expired.");
        }

        IdempotencyKey keyRecord = existingKey.orElseGet(() -> idempotencyKeyRepository.save(
                new IdempotencyKey(idempotencyKeyHeader, request.userId(), endpoint, requestHash, Instant.now().plusSeconds(86400))));

        String providerIntentId = "pi_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        PaymentAttempt attempt = paymentAttemptRepository.save(
                new PaymentAttempt(booking.getId(), idempotencyKeyHeader, providerIntentId, booking.getTotalCents()));

        CheckoutResponse response = new CheckoutResponse(
                booking.getId(),
                attempt.getId(),
                providerIntentId,
                attempt.getStatus(),
                attempt.getAmountCents(),
                false,
                idempotencyKeyHeader);

        keyRecord.recordResponse(HttpStatus.OK.value(), objectMapper.writeValueAsString(response));
        idempotencyKeyRepository.save(keyRecord);

        return response;
    }

    @Transactional
    public void cancelBooking(Long bookingId, Long userId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found: " + bookingId));

        if (!booking.getUserId().equals(userId)) {
            throw new BookingException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Booking does not belong to user.");
        }
        if (booking.getStatus() == BookingStatus.CANCELLED) {
            return;
        }
        if (booking.getStatus() != BookingStatus.CONFIRMED && booking.getStatus() != BookingStatus.PENDING_PAYMENT) {
            throw new BookingException(HttpStatus.CONFLICT, "CANNOT_CANCEL", "Booking in state " + booking.getStatus() + " cannot be cancelled.");
        }

        List<BookingItem> items = bookingItemRepository.findByBookingId(bookingId);
        List<Long> seatIds = items.stream().map(BookingItem::getSeatId).sorted().toList();
        List<SeatInventory> seats = seatRepository.findAllByIdForUpdate(seatIds);

        Instant now = Instant.now();
        for (BookingItem item : items) {
            item.deactivate();
        }
        for (SeatInventory seat : seats) {
            SeatState prev = seat.getState();
            seat.releaseHold();
            seatStateEventRepository.save(new SeatStateEvent(booking.getEventId(), seat.getId(), prev, SeatState.AVAILABLE, "BOOKING_CANCELLED"));
            eventPublisher.publishEvent(new SeatMapSseService.SeatDiffEvent(
                    booking.getEventId(), seat.getId(), seat.getSeatCode(), SeatState.AVAILABLE, "BOOKING_CANCELLED", now));
        }

        booking.setStatus(BookingStatus.CANCELLED);
        redisSeatHoldService.releaseHolds(booking.getEventId(), seatIds);
    }

    @Transactional(readOnly = true)
    public List<AuditEventView> getAuditEvents(Long eventId, long afterId) {
        List<SeatStateEvent> raw = eventId != null
                ? (afterId > 0
                    ? seatStateEventRepository.findByEventIdAndIdGreaterThanOrderByIdAsc(eventId, afterId)
                    : seatStateEventRepository.findTop50ByEventIdOrderByIdDesc(eventId))
                : seatStateEventRepository.findTop50ByOrderByIdDesc();

        Set<Long> seatIds = raw.stream().map(SeatStateEvent::getSeatId).collect(Collectors.toSet());
        Map<Long, String> codeById = seatRepository.findAllById(seatIds).stream()
                .collect(Collectors.toMap(SeatInventory::getId, SeatInventory::getSeatCode));

        return raw.stream()
                .sorted(Comparator.comparing(SeatStateEvent::getId).reversed())
                .limit(50)
                .map(ev -> new AuditEventView(
                        ev.getId(),
                        ev.getEventId(),
                        ev.getSeatId(),
                        codeById.getOrDefault(ev.getSeatId(), "#" + ev.getSeatId()),
                        ev.getFromState(),
                        ev.getToState(),
                        ev.getReason(),
                        ev.getOccurredAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public TelemetryStatusView getTelemetryStatus() {
        boolean redisUp = redisSeatHoldService.isRedisAvailable();
        return new TelemetryStatusView(
                redisUp ? "UP" : "FALLBACK_POSTGRES",
                "UP",
                dbHoldTtlSeconds,
                redisSeatHoldService.getConfiguredRedisTtlSeconds(),
                "PESSIMISTIC_WRITE",
                bookingRepository.count(),
                seatRepository.countByState(SeatState.HELD),
                bookingRepository.countByStatus(BookingStatus.NEEDS_RECONCILIATION));
    }

    public SeatInventory findNearestAvailableSeat(Long eventId, String referenceCode) {
        List<SeatInventory> all = seatRepository.findByEventIdOrderBySeatCodeAsc(eventId);
        List<SeatInventory> available = all.stream().filter(s -> s.getState() == SeatState.AVAILABLE).toList();
        if (available.isEmpty()) return null;
        if (referenceCode == null) return available.getFirst();

        Matcher refMatch = SEAT_CODE_PATTERN.matcher(referenceCode);
        String refRow = refMatch.matches() ? refMatch.group(1) : "";
        int refNum = refMatch.matches() ? Integer.parseInt(refMatch.group(2)) : 0;

        return available.stream()
                .min(Comparator.comparingInt(s -> {
                    Matcher m = SEAT_CODE_PATTERN.matcher(s.getSeatCode());
                    if (!m.matches()) return 1000;
                    int rowPenalty = m.group(1).equalsIgnoreCase(refRow) ? 0 : 100;
                    int numDist = Math.abs(Integer.parseInt(m.group(2)) - refNum);
                    return rowPenalty + numDist;
                }))
                .orElse(available.getFirst());
    }

    private String findStrandedSingleGap(List<SeatInventory> allSeats, Set<Long> selectedIds) {
        Map<String, List<SeatInventory>> rows = new HashMap<>();
        for (SeatInventory seat : allSeats) {
            Matcher m = SEAT_CODE_PATTERN.matcher(seat.getSeatCode());
            if (!m.matches()) continue;
            rows.computeIfAbsent(m.group(1), k -> new ArrayList<>()).add(seat);
        }

        for (List<SeatInventory> row : rows.values()) {
            row.sort(Comparator.comparingInt(s -> extractSeatNumber(s.getSeatCode())));
            boolean rowTouched = row.stream().anyMatch(s -> selectedIds.contains(s.getId()));
            if (!rowTouched) continue;

            for (int i = 0; i < row.size(); i++) {
                SeatInventory current = row.get(i);
                boolean isAvailableAfter = current.getState() == SeatState.AVAILABLE && !selectedIds.contains(current.getId());
                if (!isAvailableAfter) continue;

                boolean leftBlocked = (i == 0) || isOccupied(row.get(i - 1), selectedIds);
                boolean rightBlocked = (i == row.size() - 1) || isOccupied(row.get(i + 1), selectedIds);
                if (leftBlocked && rightBlocked) {
                    return current.getSeatCode();
                }
            }
        }
        return null;
    }

    private boolean isOccupied(SeatInventory s, Set<Long> selectedIds) {
        return s.getState() != SeatState.AVAILABLE || selectedIds.contains(s.getId());
    }

    private int extractSeatNumber(String seatCode) {
        Matcher m = SEAT_CODE_PATTERN.matcher(seatCode);
        return m.matches() ? Integer.parseInt(m.group(2)) : 0;
    }

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
