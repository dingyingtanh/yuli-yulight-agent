CREATE TABLE editor_account (
    username TEXT PRIMARY KEY,
    login_key TEXT UNIQUE,
    password_hash VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK ((login_key IS NULL) = (password_hash IS NULL))
);

-- 保留历史归属键。只有通过启动配置初始化后，这些用户名才能登录。
INSERT INTO editor_account(username)
SELECT 'editor'
UNION SELECT owner_id FROM asset
UNION SELECT owner_id FROM project
UNION SELECT owner_id FROM edit_plan
UNION SELECT owner_id FROM run
UNION SELECT owner_id FROM request_deduplication;
