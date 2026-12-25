-- V3__seatlock_catalog_and_features.sql
-- Enriches events with catalog metadata for SeatLock UI categories, venues, posters, and waiting-room queue flags.

ALTER TABLE events
    ADD COLUMN IF NOT EXISTS category      VARCHAR(40) NOT NULL DEFAULT 'CONCERTS',
    ADD COLUMN IF NOT EXISTS venue         VARCHAR(160) NOT NULL DEFAULT 'Main Arena',
    ADD COLUMN IF NOT EXISTS city          VARCHAR(80)  NOT NULL DEFAULT 'Bengaluru',
    ADD COLUMN IF NOT EXISTS description   TEXT         NOT NULL DEFAULT '',
    ADD COLUMN IF NOT EXISTS duration_mins INT          NOT NULL DEFAULT 120,
    ADD COLUMN IF NOT EXISTS poster_url    VARCHAR(255) NOT NULL DEFAULT '/images/concert.jpg',
    ADD COLUMN IF NOT EXISTS badge         VARCHAR(40),
    ADD COLUMN IF NOT EXISTS queue_enabled BOOLEAN      NOT NULL DEFAULT FALSE;

-- Update Event 1 (keeps existing name & A1..A5, B1..B5, VIP-1..VIP-4 seats so tests remain compatible)
UPDATE events
SET category      = 'CONCERTS',
    venue         = 'Palace Grounds Arena',
    city          = 'Bengaluru',
    description   = 'High-energy live arena showcase featuring spatial synth production and 360-degree lighting.',
    duration_mins = 150,
    poster_url    = '/images/concert.jpg',
    badge         = 'SELLING FAST',
    queue_enabled = TRUE
WHERE id = 1;

-- Add extra seats to Event 1 for richer seat-gap & group-hold demos (A6..A8, B6..B8, VIP-5..VIP-6, C1..C8)
INSERT INTO seat_inventory (event_id, seat_code, price_cents, state)
SELECT 1, s.seat_code, s.price_cents, 'AVAILABLE'
FROM (
    VALUES
        ('A6', 5000), ('A7', 5000), ('A8', 5000),
        ('B6', 7500), ('B7', 7500), ('B8', 7500),
        ('C1', 3500), ('C2', 3500), ('C3', 3500), ('C4', 3500),
        ('C5', 3500), ('C6', 3500), ('C7', 3500), ('C8', 3500),
        ('VIP-5', 299900), ('VIP-6', 299900)
) AS s(seat_code, price_cents)
WHERE EXISTS (SELECT 1 FROM events WHERE id = 1)
ON CONFLICT (event_id, seat_code) DO NOTHING;

UPDATE seat_inventory
SET price_cents = CASE
    WHEN seat_code LIKE 'VIP-%' THEN 299900
    WHEN seat_code LIKE 'B%'    THEN 149900
    WHEN seat_code LIKE 'A%'    THEN 99900
    ELSE 69900
END
WHERE event_id = 1;

-- Seed 5 more shows covering Movies, Comedy Shows, Sports Tickets, Theatrical Shows, and Festivals
INSERT INTO events (name, starts_at, category, venue, city, description, duration_mins, poster_url, badge, queue_enabled)
VALUES
    (
        'Interstellar Horizon (IMAX 70mm)',
        NOW() + INTERVAL '5 days',
        'MOVIES',
        'PVR Icon • Palladium',
        'Mumbai',
        'Laser-projected 70mm sci-fi premiere with Dolby Atmos domes and full recliner sightlines.',
        168,
        '/images/movie.jpg',
        'IMAX 70MM',
        FALSE
    ),
    (
        'Late Night Unfiltered: Stand-Up Live',
        NOW() + INTERVAL '9 days',
        'COMEDY',
        'MLR Convention Centre',
        'Bengaluru',
        'Ninety minutes of sharp observational comedy, crowd work, and surprise guest openers.',
        95,
        '/images/comedy.jpg',
        'LIVE TAPING',
        FALSE
    ),
    (
        'Royal Derby T20 Finale',
        NOW() + INTERVAL '14 days',
        'SPORTS',
        'Uppal International Stadium',
        'Hyderabad',
        'Floodlit championship clash under the pavilion lights with live pitch-side sound.',
        210,
        '/images/sports.jpg',
        'HIGH DEMAND',
        TRUE
    ),
    (
        'The Glass Symphony',
        NOW() + INTERVAL '19 days',
        'THEATRE',
        'Kamani Auditorium',
        'Delhi NCR',
        'Contemporary stage drama combining kinetic glass choreography and a live chamber quartet.',
        135,
        '/images/theatre.jpg',
        'CRITICS PICK',
        FALSE
    ),
    (
        'Neon Pulse Indie Fest',
        NOW() + INTERVAL '26 days',
        'FESTIVALS',
        'Mahalaxmi Racecourse',
        'Mumbai',
        'Open-air twilight festival bringing twelve indie electronic and alt-rock acts across two stages.',
        300,
        '/images/festival.jpg',
        'OPEN AIR',
        TRUE
    );

-- Pre-seed 30 seats per newly inserted event (A1..A8, B1..B8, C1..C8, VIP-1..VIP-6)
INSERT INTO seat_inventory (event_id, seat_code, price_cents, state)
SELECT e.id, s.seat_code,
       CASE
           WHEN s.seat_code LIKE 'VIP-%' THEN
               CASE e.category WHEN 'SPORTS' THEN 450000 WHEN 'FESTIVALS' THEN 380000 WHEN 'MOVIES' THEN 120000 ELSE 299900 END
           WHEN s.seat_code LIKE 'B%' THEN
               CASE e.category WHEN 'SPORTS' THEN 220000 WHEN 'FESTIVALS' THEN 190000 WHEN 'MOVIES' THEN 75000 ELSE 149900 END
           WHEN s.seat_code LIKE 'A%' THEN
               CASE e.category WHEN 'SPORTS' THEN 160000 WHEN 'FESTIVALS' THEN 140000 WHEN 'MOVIES' THEN 55000 ELSE 99900 END
           ELSE
               CASE e.category WHEN 'SPORTS' THEN 95000 WHEN 'FESTIVALS' THEN 85000 WHEN 'MOVIES' THEN 39000 ELSE 69900 END
       END,
       'AVAILABLE'
FROM events e
CROSS JOIN (
    VALUES
        ('A1'), ('A2'), ('A3'), ('A4'), ('A5'), ('A6'), ('A7'), ('A8'),
        ('B1'), ('B2'), ('B3'), ('B4'), ('B5'), ('B6'), ('B7'), ('B8'),
        ('C1'), ('C2'), ('C3'), ('C4'), ('C5'), ('C6'), ('C7'), ('C8'),
        ('VIP-1'), ('VIP-2'), ('VIP-3'), ('VIP-4'), ('VIP-5'), ('VIP-6')
) AS s(seat_code)
WHERE e.id > 1
ON CONFLICT (event_id, seat_code) DO NOTHING;

-- Pre-book a realistic handful of seats on events 2..6 so the seat map immediately feels alive (Event 1 stays clean for tests!)
UPDATE seat_inventory
SET state = 'BOOKED'
WHERE event_id > 1
  AND seat_code IN ('A4', 'A5', 'B3', 'B4', 'VIP-2')
  AND state = 'AVAILABLE';
