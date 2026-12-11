CREATE TABLE checklist_templates (
    id              UUID PRIMARY KEY,
    name            VARCHAR(255) NOT NULL,
    parent_type     VARCHAR(64) NOT NULL,
    is_default      BOOLEAN NOT NULL DEFAULT FALSE,
    template_json   TEXT NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL
);

CREATE TABLE visits (
    id                      UUID PRIMARY KEY,
    checklist_template_id   UUID NOT NULL REFERENCES checklist_templates(id),
    title                   VARCHAR(255) NOT NULL,
    visit_date              DATE,
    customer_name           VARCHAR(255),
    address                 VARCHAR(512),
    notes                   TEXT,
    latest_run_id           UUID,
    filled_checklist_json   TEXT,
    created_at              TIMESTAMPTZ NOT NULL,
    updated_at              TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_visits_template_id ON visits(checklist_template_id);

CREATE TABLE visit_photos (
    id                  UUID PRIMARY KEY,
    visit_id            UUID NOT NULL REFERENCES visits(id) ON DELETE CASCADE,
    filename            VARCHAR(255) NOT NULL,
    content_type        VARCHAR(128) NOT NULL,
    size_bytes          BIGINT NOT NULL,
    sha256              VARCHAR(64) NOT NULL,
    storage_key         VARCHAR(512) NOT NULL,
    thumbnail_key       VARCHAR(512),
    width               INTEGER,
    height              INTEGER,
    observation_json    TEXT,
    analyzed_at         TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_visit_photos_filename UNIQUE (visit_id, filename)
);

CREATE INDEX idx_visit_photos_visit_id ON visit_photos(visit_id);

CREATE TABLE visit_sources (
    id                  UUID PRIMARY KEY,
    visit_id            UUID NOT NULL REFERENCES visits(id) ON DELETE CASCADE,
    source_type         VARCHAR(32) NOT NULL,
    filename            VARCHAR(255) NOT NULL,
    content_type        VARCHAR(128),
    storage_key         VARCHAR(512),
    sha256              VARCHAR(64) NOT NULL,
    raw_content_json    TEXT,
    extracted_text      TEXT,
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_visit_sources_visit_id ON visit_sources(visit_id);

CREATE TABLE pipeline_runs (
    id                      UUID PRIMARY KEY,
    visit_id                UUID NOT NULL REFERENCES visits(id) ON DELETE CASCADE,
    status                  VARCHAR(32) NOT NULL,
    incremental             BOOLEAN NOT NULL DEFAULT FALSE,
    current_stage           VARCHAR(64),
    progress_percent        INTEGER NOT NULL DEFAULT 0,
    langfuse_trace_id       VARCHAR(128),
    image_artifacts_json    TEXT,
    text_artifacts_json     TEXT,
    result_checklist_json   TEXT,
    verification_json       TEXT,
    error_message           TEXT,
    started_at              TIMESTAMPTZ,
    completed_at            TIMESTAMPTZ,
    created_at              TIMESTAMPTZ NOT NULL,
    updated_at              TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_pipeline_runs_visit_id ON pipeline_runs(visit_id);

CREATE TABLE item_overrides (
    id                  UUID PRIMARY KEY,
    visit_id            UUID NOT NULL REFERENCES visits(id) ON DELETE CASCADE,
    item_id             VARCHAR(128) NOT NULL,
    value_json          TEXT,
    status              VARCHAR(32),
    note                TEXT,
    locked              BOOLEAN NOT NULL DEFAULT TRUE,
    evidence_json       TEXT,
    created_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_item_overrides_visit_item UNIQUE (visit_id, item_id)
);

CREATE INDEX idx_item_overrides_visit_id ON item_overrides(visit_id);
