-- Customer WhatsApp survey: one conversation per approved request, its messages,
-- and (separately) the private funding answers. Funding answers never leave their table.
CREATE TABLE customer_conversations (
    id                  UUID PRIMARY KEY,
    visit_id            UUID NOT NULL REFERENCES visits(id) ON DELETE CASCADE,
    status              VARCHAR(16) NOT NULL,
    language            VARCHAR(8) NOT NULL,
    channel             VARCHAR(32) NOT NULL,
    customer_phone      VARCHAR(32),
    include_funding     BOOLEAN NOT NULL DEFAULT FALSE,
    funding_mode        VARCHAR(16) NOT NULL DEFAULT 'NONE',
    funding_status      VARCHAR(16) NOT NULL DEFAULT 'NOT_REQUESTED',
    funding_step        VARCHAR(32),
    funding_retries     INTEGER NOT NULL DEFAULT 0,
    funding_total_eur   INTEGER,
    planned_cost_eur    INTEGER,
    topics_json         TEXT NOT NULL,
    follow_up_rounds    INTEGER NOT NULL DEFAULT 0,
    draft_message       TEXT,
    source_filename     VARCHAR(255),
    approved_at         TIMESTAMPTZ,
    completed_at        TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_customer_conversations_visit ON customer_conversations(visit_id, created_at);
CREATE INDEX idx_customer_conversations_phone ON customer_conversations(customer_phone);

CREATE TABLE customer_chat_messages (
    id                  UUID PRIMARY KEY,
    conversation_id     UUID NOT NULL REFERENCES customer_conversations(id) ON DELETE CASCADE,
    direction           VARCHAR(8) NOT NULL,
    kind                VARCHAR(16) NOT NULL,
    body                TEXT,
    funding             BOOLEAN NOT NULL DEFAULT FALSE,
    photo_filenames     TEXT,
    processed           BOOLEAN NOT NULL DEFAULT FALSE,
    delivery            VARCHAR(16) NOT NULL DEFAULT 'SENT',
    external_id         VARCHAR(128),
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_customer_chat_messages_conversation ON customer_chat_messages(conversation_id, created_at);

-- Private: back office only. Income is stored as a band, never as an amount.
CREATE TABLE customer_funding_answers (
    id                      UUID PRIMARY KEY,
    conversation_id         UUID NOT NULL UNIQUE REFERENCES customer_conversations(id) ON DELETE CASCADE,
    visit_id                UUID NOT NULL REFERENCES visits(id) ON DELETE CASCADE,
    occupancy               VARCHAR(24),
    permit_older_than_5y    VARCHAR(8),
    housing_units           INTEGER,
    heating_type            VARCHAR(24),
    heating_age_years       INTEGER,
    heating_working         VARCHAR(8),
    income_band             VARCHAR(24),
    child_with_kindergeld   VARCHAR(8),
    estimate_percent        INTEGER,
    estimate_amount_eur     INTEGER,
    eligible_cost_eur       INTEGER,
    cost_assumed            BOOLEAN,
    rules_as_of             VARCHAR(16),
    created_at              TIMESTAMPTZ NOT NULL,
    updated_at              TIMESTAMPTZ NOT NULL
);