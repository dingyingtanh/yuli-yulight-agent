CREATE TABLE model_usage (
    id UUID PRIMARY KEY,
    attempt_order BIGINT GENERATED ALWAYS AS IDENTITY,
    owner_id TEXT NOT NULL,
    kind VARCHAR(20) NOT NULL CHECK (kind IN ('GENERATION', 'PLAN', 'REGION_CLOUD')),
    usage_date DATE NOT NULL,
    units INTEGER NOT NULL CHECK (units > 0),
    run_id UUID REFERENCES run(id),
    project_id UUID,
    request_key VARCHAR(128),
    status VARCHAR(16) NOT NULL CHECK (status IN ('QUEUED', 'SUBMITTED', 'COMPLETED')),
    model TEXT,
    mock_provider BOOLEAN NOT NULL DEFAULT FALSE,
    image_rate NUMERIC CHECK (image_rate >= 0),
    input_rate NUMERIC CHECK (input_rate >= 0),
    output_rate NUMERIC CHECK (output_rate >= 0),
    image_count INTEGER CHECK (image_count >= 0),
    prompt_tokens INTEGER CHECK (prompt_tokens >= 0),
    completion_tokens INTEGER CHECK (completion_tokens >= 0),
    estimated_cost_cny NUMERIC CHECK (estimated_cost_cny >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CHECK ((kind = 'PLAN' AND run_id IS NULL AND project_id IS NOT NULL)
        OR (kind <> 'PLAN' AND run_id IS NOT NULL AND project_id IS NULL AND request_key IS NULL))
);

CREATE INDEX model_usage_owner_date_idx ON model_usage (owner_id, usage_date DESC, kind);
CREATE INDEX model_usage_run_idx ON model_usage (run_id, attempt_order DESC) WHERE run_id IS NOT NULL;
CREATE UNIQUE INDEX model_usage_plan_request_idx ON model_usage (owner_id, project_id, request_key)
    WHERE kind = 'PLAN' AND request_key IS NOT NULL;

ALTER TABLE job ADD COLUMN model_usage_id UUID REFERENCES model_usage(id);
