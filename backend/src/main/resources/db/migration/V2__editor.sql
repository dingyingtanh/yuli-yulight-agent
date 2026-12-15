CREATE TABLE asset (
    id UUID PRIMARY KEY,
    owner_id VARCHAR(160) NOT NULL,
    object_key VARCHAR(128) NOT NULL UNIQUE,
    media_type VARCHAR(24) NOT NULL,
    width INTEGER NOT NULL CHECK (width > 0),
    height INTEGER NOT NULL CHECK (height > 0),
    sha256 CHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE project (
    id UUID PRIMARY KEY,
    owner_id VARCHAR(160) NOT NULL,
    title VARCHAR(120) NOT NULL,
    revision BIGINT NOT NULL CHECK (revision > 0),
    head_version_id UUID,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX project_owner_updated_idx ON project(owner_id, updated_at DESC, id);

CREATE TABLE project_version (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES project(id),
    previous_version_id UUID,
    document JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(project_id, id),
    FOREIGN KEY (project_id, previous_version_id) REFERENCES project_version(project_id, id)
);

ALTER TABLE project ADD CONSTRAINT project_head_fk
    FOREIGN KEY (id, head_version_id) REFERENCES project_version(project_id, id);

CREATE TABLE project_redo (
    project_id UUID NOT NULL REFERENCES project(id),
    version_id UUID NOT NULL,
    position BIGINT NOT NULL,
    PRIMARY KEY(project_id, position),
    FOREIGN KEY (project_id, version_id) REFERENCES project_version(project_id, id)
);
