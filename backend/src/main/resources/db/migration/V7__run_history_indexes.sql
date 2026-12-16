-- 在提交生图请求前记下本次模型标识。旧任务和未提交的任务保持空值。
ALTER TABLE run ADD COLUMN generation_model TEXT;

-- 历史翻页与恢复订阅都只读取当前账号的记录，按时间和 ID 确定顺序。
CREATE INDEX run_generation_history_idx ON run (owner_id, created_at DESC, id DESC)
    WHERE kind = 'GENERATION';

CREATE INDEX run_active_owner_idx ON run (owner_id, created_at DESC, id DESC)
    WHERE status IN ('QUEUED', 'RUNNING');
