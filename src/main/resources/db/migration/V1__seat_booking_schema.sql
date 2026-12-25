-- V1__seat_booking_schema.sql

CREATE TABLE events (
    id              BIGSERIAL PRIMARY KEY,
    name            VARCHAR(200) NOT NULL,
    starts_at       TIMESTAMPTZ NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Inventory rows are pre-seeded per event (e.g., A1, A2, VIP-1)
CREATE TABLE seat_inventory (
    id              BIGSERIAL PRIMARY KEY,
    event_id        BIGINT NOT NULL REFERENCES events(id),
    seat_code       VARCHAR(32) NOT NULL,
    price_cents     BIGINT NOT NULL CHECK (price_cents >= 0),
    state           VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE'
                    CHECK (state IN ('AVAILABLE', 'HELD', 'BOOKED', 'BLOCKED')),
    hold_token      UUID,
    held_by_user_id BIGINT,
    hold_expires_at TIMESTAMPTZ,
    booked_booking_id BIGINT,
    version         BIGINT NOT NULL DEFAULT 0, -- JPA @Version for optimistic locking
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (event_id, seat_code),
    CONSTRAINT chk_hold_consistency CHECK (
        (state = 'HELD' AND hold_token IS NOT NULL AND hold_expires_at IS NOT NULL)
        OR (state <> 'HELD')
    )
);

CREATE INDEX idx_seat_inventory_event_state ON seat_inventory (event_id, state);
CREATE INDEX idx_seat_inventory_hold_expiry ON seat_inventory (hold_expires_at) WHERE state = 'HELD';

CREATE TABLE bookings (
    id              BIGSERIAL PRIMARY KEY,
    event_id        BIGINT NOT NULL REFERENCES events(id),
    user_id         BIGINT NOT NULL,
    hold_token      UUID NOT NULL,
    status          VARCHAR(32) NOT NULL DEFAULT 'PENDING_PAYMENT'
                    CHECK (status IN (
                        'PENDING_PAYMENT',
                        'CONFIRMED',
                        'EXPIRED',
                        'CANCELLED',
                        'NEEDS_RECONCILIATION'
                    )),
    total_cents     BIGINT NOT NULL CHECK (total_cents >= 0),
    expires_at      TIMESTAMPTZ NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Link table enforces: at most ONE active/confirmed booking per seat
CREATE TABLE booking_items (
    id              BIGSERIAL PRIMARY KEY,
    booking_id      BIGINT NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
    seat_id         BIGINT NOT NULL REFERENCES seat_inventory(id),
    price_cents     BIGINT NOT NULL,
    is_active       BOOLEAN NOT NULL DEFAULT TRUE, -- false when released/expired/refunded
    UNIQUE (booking_id, seat_id)
);

-- Partial unique index: hard DB guarantee against two active bookings on the same seat
CREATE UNIQUE INDEX uq_active_seat_booking
    ON booking_items (seat_id)
    WHERE is_active = TRUE;

CREATE TABLE idempotency_keys (
    idempotency_key VARCHAR(128) PRIMARY KEY,
    user_id         BIGINT NOT NULL,
    endpoint        VARCHAR(128) NOT NULL,
    request_hash    CHAR(64) NOT NULL,
    response_status INT,
    response_body   JSONB,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at      TIMESTAMPTZ NOT NULL
);

CREATE TABLE payment_attempts (
    id                  BIGSERIAL PRIMARY KEY,
    booking_id          BIGINT NOT NULL REFERENCES bookings(id),
    idempotency_key     VARCHAR(128) NOT NULL REFERENCES idempotency_keys(idempotency_key),
    provider_intent_id  VARCHAR(128),
    amount_cents        BIGINT NOT NULL CHECK (amount_cents >= 0),
    status              VARCHAR(24) NOT NULL DEFAULT 'INITIATED'
                        CHECK (status IN ('INITIATED', 'SUCCEEDED', 'FAILED', 'ABANDONED')),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Deduplicates late, retried, or out-of-order gateway webhooks
CREATE TABLE webhook_events (
    provider_event_id   VARCHAR(128) PRIMARY KEY,
    event_type          VARCHAR(64) NOT NULL,
    payload             JSONB NOT NULL,
    processed_at        TIMESTAMPTZ,
    outcome             VARCHAR(32) -- APPLIED, DUPLICATE, RECONCILE_QUEUED, FAILED
);

-- Append-only audit trail for SSE diffs, debugging, and reconciliation
CREATE TABLE seat_state_events (
    id              BIGSERIAL PRIMARY KEY,
    event_id        BIGINT NOT NULL REFERENCES events(id),
    seat_id         BIGINT NOT NULL REFERENCES seat_inventory(id),
    from_state      VARCHAR(20),
    to_state        VARCHAR(20) NOT NULL,
    reason          VARCHAR(64) NOT NULL, -- HOLD_ACQUIRED, HOLD_EXPIRED, BOOKED, LATE_WEBHOOK_CONFLICT
    occurred_at     TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
