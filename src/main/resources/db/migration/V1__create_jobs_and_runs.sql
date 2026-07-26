-- Core scheduler schema.
--
-- Design notes:
--  * next_run_at is precomputed and stored so the poller is an indexed range scan
--    rather than cron math over every row on every tick.
--  * status / trigger_type use TEXT + CHECK rather than a native PG enum: same
--    integrity guarantee, but adding a value later is a plain migration instead of
--    ALTER TYPE (which cannot run inside a transaction on older PG versions).

CREATE TABLE jobs (
    id              UUID PRIMARY KEY,
    name            TEXT        NOT NULL,
    cron_expression TEXT        NOT NULL,
    timezone        TEXT        NOT NULL DEFAULT 'UTC',
    enabled         BOOLEAN     NOT NULL DEFAULT TRUE,
    deleted         BOOLEAN     NOT NULL DEFAULT FALSE,
    payload         JSONB       NOT NULL DEFAULT '{}'::jsonb,
    max_retries     INT         NOT NULL DEFAULT 3 CHECK (max_retries >= 0),
    timeout_seconds INT         NOT NULL DEFAULT 30 CHECK (timeout_seconds > 0),
    next_run_at     TIMESTAMPTZ,
    last_run_at     TIMESTAMPTZ,
    version         BIGINT      NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- The poller's only query: due, enabled, not deleted, oldest first.
CREATE INDEX idx_jobs_due ON jobs (next_run_at)
    WHERE enabled AND NOT deleted;

CREATE TABLE job_runs (
    id            UUID PRIMARY KEY,
    job_id        UUID        NOT NULL REFERENCES jobs (id),
    status        TEXT        NOT NULL
        CHECK (status IN ('SCHEDULED', 'RUNNING', 'SUCCESS', 'FAILED', 'RETRYING')),
    attempt       INT         NOT NULL DEFAULT 0 CHECK (attempt >= 0),
    -- The fire time this run belongs to. Together with attempt this is the
    -- idempotency key: two nodes racing on the same tick cannot both insert.
    scheduled_for TIMESTAMPTZ NOT NULL,
    trigger_type  TEXT        NOT NULL DEFAULT 'CRON'
        CHECK (trigger_type IN ('CRON', 'MANUAL')),
    -- Which replica claimed the run. Makes the multi-container demo verifiable.
    executed_by   TEXT,
    started_at    TIMESTAMPTZ,
    finished_at   TIMESTAMPTZ,
    duration_ms   BIGINT,
    error_message TEXT,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Layer 2 of the idempotency guarantee (layer 1 is ShedLock). attempt is part of
-- the key so retries append new auditable rows instead of mutating history.
CREATE UNIQUE INDEX uq_job_runs_fire ON job_runs (job_id, scheduled_for, attempt);

CREATE INDEX idx_job_runs_history ON job_runs (job_id, scheduled_for DESC, attempt DESC);
CREATE INDEX idx_job_runs_status ON job_runs (status);
