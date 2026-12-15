CREATE TABLE request_deduplication (
    owner_id TEXT NOT NULL,
    scope TEXT NOT NULL,
    request_key VARCHAR(128) NOT NULL,
    payload_sha CHAR(64) NOT NULL,
    response JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, scope, request_key)
);
