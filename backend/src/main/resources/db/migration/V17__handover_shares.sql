-- Unguessable, revocable read-only links to a visit's planner handover.
CREATE TABLE handover_shares (
    id          UUID PRIMARY KEY,
    visit_id    UUID NOT NULL REFERENCES visits(id) ON DELETE CASCADE,
    token       VARCHAR(64) NOT NULL,
    revoked_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_handover_shares_token UNIQUE (token)
);

CREATE INDEX idx_handover_shares_visit_id ON handover_shares(visit_id);
