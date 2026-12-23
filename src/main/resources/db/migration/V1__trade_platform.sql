-- =============================================================================================
-- Trade capture: durable identity + immutable versions + product-specific extension tables
-- =============================================================================================

CREATE TABLE trade (
    trade_id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    product_type        TEXT        NOT NULL CHECK (product_type IN ('FCN', 'BOND')),
    external_reference  TEXT,
    created_at          TIMESTAMPTZ NOT NULL
);

CREATE TABLE trade_version (
    trade_version_id    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    trade_id            BIGINT      NOT NULL REFERENCES trade (trade_id),
    version_number      INT         NOT NULL CHECK (version_number > 0),
    previous_version_id BIGINT REFERENCES trade_version (trade_version_id),
    status              TEXT        NOT NULL CHECK (status IN
                            ('DRAFT', 'BOOKED', 'REJECTED', 'SUPERSEDED', 'CANCELLED', 'MATURED', 'TERMINATED_EARLY')),
    is_latest           BOOLEAN     NOT NULL DEFAULT FALSE,
    counterparty        TEXT        NOT NULL,
    direction           TEXT        NOT NULL CHECK (direction IN ('BUY', 'SELL')),
    trade_date          DATE        NOT NULL,
    value_date          DATE        NOT NULL,
    currency            TEXT        NOT NULL,
    notional            NUMERIC(28, 8) NOT NULL CHECK (notional > 0),
    idempotency_key     TEXT UNIQUE,
    request_hash        TEXT,
    created_by          TEXT        NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL,
    UNIQUE (trade_id, version_number)
);

-- The database guarantees that "latest version" is never ambiguous.
CREATE UNIQUE INDEX ux_trade_version_latest ON trade_version (trade_id) WHERE is_latest;

CREATE TABLE fcn_terms (
    trade_version_id    BIGINT PRIMARY KEY REFERENCES trade_version (trade_version_id),
    basket_type         TEXT           NOT NULL CHECK (basket_type IN ('WORST_OF')),
    coupon_rate         NUMERIC(12, 8) NOT NULL,
    day_count           TEXT           NOT NULL CHECK (day_count IN ('ACT_365')),
    ko_observation      TEXT           NOT NULL CHECK (ko_observation IN ('MONTHLY')),
    payout_frequency    TEXT           NOT NULL CHECK (payout_frequency IN ('AT_MATURITY')),
    maturity_date       DATE           NOT NULL,
    settlement_currency TEXT           NOT NULL
);

CREATE TABLE fcn_underlying (
    trade_version_id    BIGINT         NOT NULL REFERENCES fcn_terms (trade_version_id),
    position            INT            NOT NULL,
    symbol              TEXT           NOT NULL,
    spot                NUMERIC(28, 8) NOT NULL CHECK (spot > 0),
    strike              NUMERIC(28, 8) NOT NULL CHECK (strike > 0),
    knock_out           NUMERIC(28, 8) NOT NULL CHECK (knock_out > 0),
    PRIMARY KEY (trade_version_id, symbol)
);

-- "Find every live trade that references BTC" is a plain join, which is why the basket is not JSON.
CREATE INDEX ix_fcn_underlying_symbol ON fcn_underlying (symbol);

CREATE TABLE bond_terms (
    trade_version_id     BIGINT PRIMARY KEY REFERENCES trade_version (trade_version_id),
    isin                 TEXT           NOT NULL,
    issuer               TEXT           NOT NULL,
    security_description TEXT           NOT NULL,
    coupon_rate          NUMERIC(12, 8) NOT NULL,
    coupon_frequency     INT            NOT NULL CHECK (coupon_frequency IN (1, 2, 4)),
    bond_maturity        DATE           NOT NULL,
    price                NUMERIC(18, 8) NOT NULL,
    consideration        NUMERIC(28, 8) NOT NULL,
    settlement_date      DATE           NOT NULL
);

-- =============================================================================================
-- Lifecycle event log: the audit trail. Append-only.
-- =============================================================================================

CREATE TABLE lifecycle_event (
    lifecycle_event_id  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    trade_id            BIGINT      NOT NULL REFERENCES trade (trade_id),
    event_type          TEXT        NOT NULL CHECK (event_type IN ('BOOKING', 'AMENDMENT', 'CANCELLATION', 'FIXING')),
    status              TEXT        NOT NULL CHECK (status IN ('APPLIED', 'REJECTED')),
    previous_version_id BIGINT REFERENCES trade_version (trade_version_id),
    resulting_version_id BIGINT REFERENCES trade_version (trade_version_id),
    correlation_id      TEXT UNIQUE,
    payload             JSONB       NOT NULL,
    created_by          TEXT        NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_lifecycle_event_trade ON lifecycle_event (trade_id, lifecycle_event_id);

CREATE FUNCTION forbid_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER lifecycle_event_append_only BEFORE UPDATE OR DELETE ON lifecycle_event
    FOR EACH ROW EXECUTE FUNCTION forbid_mutation();

CREATE TABLE fixing_observation (
    fixing_observation_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    lifecycle_event_id    BIGINT         NOT NULL REFERENCES lifecycle_event (lifecycle_event_id),
    trade_version_id      BIGINT         NOT NULL REFERENCES trade_version (trade_version_id),
    observation_date      DATE           NOT NULL,
    underlying_symbol     TEXT           NOT NULL,
    observed_price        NUMERIC(28, 8) NOT NULL,
    knock_out_level_reached BOOLEAN      NOT NULL,
    below_strike          BOOLEAN        NOT NULL,
    -- a market-data retry can never double-process a knock-out
    UNIQUE (trade_version_id, underlying_symbol, observation_date)
);

-- =============================================================================================
-- Pre-trade checks
-- =============================================================================================

CREATE TABLE pre_trade_check_result (
    check_result_id     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    trade_version_id    BIGINT      NOT NULL REFERENCES trade_version (trade_version_id),
    check_name          TEXT        NOT NULL,
    result              TEXT        NOT NULL CHECK (result IN ('PASS', 'FAIL')),
    evaluated_value     TEXT,
    threshold           TEXT,
    message             TEXT,
    created_at          TIMESTAMPTZ NOT NULL
);

-- =============================================================================================
-- Downstream: cashflows, settlements, confirmations. All pinned to a trade version.
-- =============================================================================================

CREATE TABLE cashflow (
    cashflow_id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    trade_version_id    BIGINT         NOT NULL REFERENCES trade_version (trade_version_id),
    lifecycle_event_id  BIGINT REFERENCES lifecycle_event (lifecycle_event_id),
    cashflow_type       TEXT           NOT NULL CHECK (cashflow_type IN
                            ('PURCHASE_SETTLEMENT', 'COUPON', 'REDEMPTION', 'MATURITY_PAYOUT',
                             'EARLY_REDEMPTION', 'PHYSICAL_DELIVERY')),
    leg                 TEXT           NOT NULL CHECK (leg IN ('PAY', 'RECEIVE')),
    due_date            DATE           NOT NULL,
    currency            TEXT           NOT NULL,
    projected_amount    NUMERIC(28, 8),
    actual_amount       NUMERIC(28, 8),
    is_conditional      BOOLEAN        NOT NULL,
    status              TEXT           NOT NULL CHECK (status IN ('PROJECTED', 'ACTUAL', 'CANCELLED')),
    created_at          TIMESTAMPTZ    NOT NULL,
    updated_at          TIMESTAMPTZ    NOT NULL
);

CREATE INDEX ix_cashflow_version_status ON cashflow (trade_version_id, status);
CREATE INDEX ix_cashflow_due_status ON cashflow (due_date, status);

CREATE TABLE settlement (
    settlement_id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    cashflow_id              BIGINT         NOT NULL UNIQUE REFERENCES cashflow (cashflow_id),
    trade_version_id         BIGINT         NOT NULL REFERENCES trade_version (trade_version_id),
    settlement_date          DATE           NOT NULL,
    amount                   NUMERIC(28, 8) NOT NULL,
    currency                 TEXT           NOT NULL,
    direction                TEXT           NOT NULL CHECK (direction IN ('PAY', 'RECEIVE')),
    settlement_type          TEXT           NOT NULL CHECK (settlement_type IN ('CASH', 'SECURITY')),
    counterparty_account_ref TEXT           NOT NULL,
    status                   TEXT           NOT NULL CHECK (status IN
                                 ('PENDING', 'INSTRUCTED', 'MATCHED', 'SETTLED', 'FAILED', 'CANCELLED')),
    failure_reason           TEXT,
    created_at               TIMESTAMPTZ    NOT NULL,
    updated_at               TIMESTAMPTZ    NOT NULL
);

CREATE INDEX ix_settlement_date_status ON settlement (settlement_date, status);

CREATE TABLE confirmation (
    confirmation_id     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    trade_version_id    BIGINT      NOT NULL UNIQUE REFERENCES trade_version (trade_version_id),
    status              TEXT        NOT NULL CHECK (status IN ('PENDING', 'GENERATED', 'SENT', 'FAILED')),
    document            JSONB,
    document_ref        TEXT,
    retry_count         INT         NOT NULL DEFAULT 0,
    last_error          TEXT,
    generated_at        TIMESTAMPTZ,
    sent_at             TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL
);

-- =============================================================================================
-- Messaging plumbing: transactional outbox, consumer de-duplication, operational exceptions
-- =============================================================================================

CREATE TABLE outbox_event (
    outbox_id       BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id        UUID        NOT NULL UNIQUE,
    topic           TEXT        NOT NULL,
    event_type      TEXT        NOT NULL,
    aggregate_key   TEXT        NOT NULL,
    payload         JSONB       NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    published_at    TIMESTAMPTZ
);

CREATE INDEX ix_outbox_unpublished ON outbox_event (outbox_id) WHERE published_at IS NULL;

CREATE TABLE processed_event (
    consumer        TEXT        NOT NULL,
    event_id        UUID        NOT NULL,
    processed_at    TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (consumer, event_id)
);

CREATE TABLE operational_exception (
    exception_id    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    category        TEXT        NOT NULL CHECK (category IN
                        ('EVENT_PROCESSING_FAILED', 'SETTLEMENT_BREAK', 'CONFIRMATION_FAILED')),
    consumer        TEXT,
    trade_id        BIGINT,
    reference       TEXT,
    detail          TEXT        NOT NULL,
    event_payload   JSONB,
    attempts        INT         NOT NULL DEFAULT 0,
    status          TEXT        NOT NULL CHECK (status IN ('OPEN', 'RESOLVED')),
    created_at      TIMESTAMPTZ NOT NULL,
    resolved_at     TIMESTAMPTZ
);

CREATE INDEX ix_operational_exception_open ON operational_exception (status, category);
