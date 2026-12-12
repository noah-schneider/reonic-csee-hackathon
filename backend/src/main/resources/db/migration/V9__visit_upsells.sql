-- Consultant decisions on rule-based additional offers. Suggestions themselves are recomputed from the
-- current checklist; only what the consultant did with them is stored.
CREATE TABLE visit_upsells (
    id          UUID PRIMARY KEY,
    visit_id    UUID NOT NULL REFERENCES visits(id) ON DELETE CASCADE,
    offer_id    VARCHAR(64) NOT NULL,
    mentioned   BOOLEAN NOT NULL DEFAULT FALSE,
    interested  VARCHAR(8),
    dismissed   BOOLEAN NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_visit_upsells_visit_offer UNIQUE (visit_id, offer_id)
);

CREATE INDEX idx_visit_upsells_visit_id ON visit_upsells(visit_id);
