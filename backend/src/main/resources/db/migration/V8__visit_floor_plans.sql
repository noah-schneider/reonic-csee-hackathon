-- Floor plans are reference drawings, not visit evidence. They live in their own
-- table so the photo analysis pipeline never sees them.
CREATE TABLE visit_floor_plans (
    id              UUID PRIMARY KEY,
    visit_id        UUID NOT NULL REFERENCES visits(id) ON DELETE CASCADE,
    filename        VARCHAR(255) NOT NULL,
    content_type    VARCHAR(128) NOT NULL,
    size_bytes      BIGINT NOT NULL,
    sha256          VARCHAR(64) NOT NULL,
    storage_key     VARCHAR(512) NOT NULL,
    width           INTEGER,
    height          INTEGER,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_visit_floor_plans_visit_id ON visit_floor_plans(visit_id);
