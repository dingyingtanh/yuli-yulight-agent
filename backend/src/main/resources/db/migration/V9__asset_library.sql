ALTER TABLE asset
    ADD COLUMN library_source VARCHAR(16) CHECK (library_source IN ('UPLOAD', 'GENERATED', 'UNKNOWN')),
    ADD COLUMN original_filename VARCHAR(200),
    ADD COLUMN library_name VARCHAR(120),
    ADD COLUMN category VARCHAR(40),
    ADD COLUMN favorite BOOLEAN NOT NULL DEFAULT FALSE;

-- 成功文生图记录可以佐证素材来源。一般编辑任务和旧版上传无法据此分类。
UPDATE asset AS a
SET library_source = 'GENERATED'
FROM run AS r
CROSS JOIN LATERAL jsonb_array_elements_text(
    CASE WHEN jsonb_typeof(r.asset_ids) = 'array' THEN r.asset_ids ELSE '[]'::jsonb END
) AS candidate(value)
WHERE r.kind = 'GENERATION'
  AND r.status = 'SUCCEEDED'
  AND a.owner_id = r.owner_id
  AND a.id = CASE WHEN pg_input_is_valid(candidate.value, 'uuid') THEN candidate.value::uuid END;

CREATE INDEX asset_library_page_idx ON asset (owner_id, created_at DESC, id DESC)
    WHERE library_source IS NOT NULL;
