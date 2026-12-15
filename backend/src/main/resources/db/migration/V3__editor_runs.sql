CREATE TABLE edit_plan (
    id UUID PRIMARY KEY,
    owner_id TEXT NOT NULL,
    project_id UUID NOT NULL REFERENCES project(id),
    base_revision BIGINT NOT NULL,
    status TEXT NOT NULL DEFAULT 'AWAITING_CONFIRMATION',
    run_id UUID,
    tool_version INTEGER NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE plan_step (
    plan_id UUID NOT NULL REFERENCES edit_plan(id),
    position INTEGER NOT NULL,
    specification JSONB NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING',
    output_version BIGINT,
    PRIMARY KEY (plan_id, position)
);

CREATE TABLE run (
    id UUID PRIMARY KEY,
    owner_id TEXT NOT NULL,
    project_id UUID REFERENCES project(id),
    plan_id UUID REFERENCES edit_plan(id),
    expected_revision BIGINT,
    kind TEXT NOT NULL,
    payload JSONB NOT NULL,
    status TEXT NOT NULL DEFAULT 'QUEUED',
    asset_ids JSONB NOT NULL DEFAULT '[]',
    message TEXT,
    last_event_sequence BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

ALTER TABLE edit_plan ADD CONSTRAINT edit_plan_run_fk FOREIGN KEY (run_id) REFERENCES run(id);
CREATE UNIQUE INDEX active_plan_per_project ON run (project_id)
    WHERE plan_id IS NOT NULL AND status IN ('QUEUED', 'RUNNING');

CREATE TABLE job (
    run_id UUID NOT NULL REFERENCES run(id),
    position INTEGER NOT NULL,
    status TEXT NOT NULL DEFAULT 'QUEUED',
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_until TIMESTAMPTZ,
    lease_token UUID,
    attempts INTEGER NOT NULL DEFAULT 0,
    provider_intent BOOLEAN NOT NULL DEFAULT false,
    provider_ticket TEXT,
    PRIMARY KEY (run_id, position)
);
CREATE INDEX job_dispatch ON job (available_at) WHERE status IN ('QUEUED', 'RUNNING');

CREATE TABLE run_event (
    run_id UUID NOT NULL REFERENCES run(id),
    sequence BIGINT NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (run_id, sequence)
);
