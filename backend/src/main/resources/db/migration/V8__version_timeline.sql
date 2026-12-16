-- 旧快照只保留原有时间与画布，来源不从修订号或任务时间反推。
ALTER TABLE project_version
    ADD COLUMN source TEXT,
    ADD COLUMN tool_id TEXT,
    ADD COLUMN run_id UUID,
    ADD COLUMN step_number INTEGER CHECK (step_number > 0);

CREATE INDEX project_version_timeline_idx ON project_version (project_id, created_at DESC, id DESC);

-- 同一次 Agent 运行中每个已提交的步骤只对应一个快照，可跨页查找首步的前置版本。
CREATE UNIQUE INDEX project_version_run_step_idx ON project_version (run_id, step_number)
    WHERE run_id IS NOT NULL;
