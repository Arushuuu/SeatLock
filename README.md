# SeatLock — Real-Time Event & Seat Booking Platform

Full-stack **Spring Boot 4.2.1 + PostgreSQL 18 + Redis + Vanilla HTML/CSS/JS** ticketing application featuring the **SeatLock** design system (`Oxanium` typeface + `#9FA1FF`, `#B5BAFF`, `#AEE2FF`, `#D9F9DF` palette).

## Key Features Built

### Real UX Differentiators
1. **Zero-Surprise Live Seat Map (SSE):** Every hold, expiry, rescue switch, and confirmation pushes live diffs over `/api/events/{eventId}/seats/stream` right after DB commit.
2. **Graceful Late-Payment Rescue:** When a payment webhook arrives after hold expiry (`NEEDS_RECONCILIATION`), users see a one-click rescue card to **Auto-Switch to Nearest Available Seat** or take an **Instant Refund**.
3. **Smart Seat-Gap Guard & Atomic Group Hold:** Warns/blocks selections that strand a single empty seat in a row, and locks 2/3/4 adjacent seats in one atomic transaction via `/api/events/{eventId}/holds/adjacent`.
4. **Transparent Waiting Room Queue + Synced TTL Countdown:** High-demand shows display an exact queue position, estimated wait, admission token, and live Redis/PostgreSQL TTL timer.

### Portfolio Differentiators
1. **Chaos / Debug Lab Drawer:**
   - **Concurrent Race Simulator:** Fires 2 or 5 simultaneous `POST /api/events/{eventId}/holds` requests at the exact same millisecond, showing `201 Created` (winner) vs `409 Conflict` (blocked) with real latency ms.
   - **Delayed Webhook Rescue Pipeline:** Force-expire your active hold → re-book as Rival User `#999` → fire late `payment.succeeded` webhook → watch `NEEDS_RECONCILIATION` catch it live.
2. **Live Architecture Telemetry Dock:** Real-time drawer displaying active lock mode (`FOR UPDATE` pessimistic vs `@Version` optimistic), Redis/PG cache status, live TTL countdown, `Idempotency-Key` replay status, and streaming `seat_state_events` audit logs.

## Running Locally (Windows PowerShell)

1. Start PostgreSQL 18 and Redis (one command):
   ```powershell
   docker compose up -d
   ```
   *(Already running `seatbook-pg`? Just add Redis with `docker run --name seatbook-redis -p 6379:6379 -d redis:7-alpine`, or skip Redis — SeatLock gracefully falls back to PostgreSQL locks.)*

2. Start the backend **and** SeatLock frontend together:
   ```powershell
   mvn spring-boot:run
   ```
   Open **http://localhost:8080** in your browser.

3. Run the integration tests (PostgreSQL 18 via Testcontainers):
   ```powershell
   mvn test
   ```

## Core API Endpoints

- `GET /api/events` — Catalog with categories, venues, posters, open-seat counts, and min price
- `GET /api/events/{eventId}/seats` — Live seat inventory
- `GET /api/events/{eventId}/seats/stream` — SSE stream for real-time seat diffs
- `POST /api/events/{eventId}/holds` — Atomic hold (`lockMode`: `PESSIMISTIC` or `OPTIMISTIC`, `allowSingleGap`)
- `POST /api/events/{eventId}/holds/adjacent` — Atomic group hold for adjacent seats
- `POST /api/events/{eventId}/queue/join` & `GET /api/events/{eventId}/queue/status` — Waiting room
- `POST /api/bookings/{bookingId}/checkout` — Idempotent checkout (`Idempotency-Key` header)
- `GET /api/bookings/{bookingId}/ttl` — Synced server/Redis hold countdown
- `POST /api/webhooks/payments` — Payment webhook processor & deduplicator
- `POST /api/bookings/{bookingId}/reconcile/switch` & `/refund` — Late-payment rescue
- `GET /api/telemetry/status` & `/audit-events` — Telemetry & `seat_state_events` feed
- `POST /api/chaos/bookings/{bookingId}/expire` — Demo force-expire endpoint
