-- V2__seed_sample_event.sql
-- Pre-seeds one sample event with 14 seats so the API is immediately testable.

INSERT INTO events (name, starts_at)
VALUES ('Spring Boot Live Arena Tour', NOW() + INTERVAL '30 days');

INSERT INTO seat_inventory (event_id, seat_code, price_cents, state)
SELECT
    e.id,
    s.seat_code,
    s.price_cents,
    'AVAILABLE'
FROM events e
CROSS JOIN (
    VALUES
        ('A1', 5000), ('A2', 5000), ('A3', 5000), ('A4', 5000), ('A5', 5000),
        ('B1', 7500), ('B2', 7500), ('B3', 7500), ('B4', 7500), ('B5', 7500),
        ('VIP-1', 15000), ('VIP-2', 15000), ('VIP-3', 15000), ('VIP-4', 15000)
) AS s(seat_code, price_cents)
WHERE e.name = 'Spring Boot Live Arena Tour';
