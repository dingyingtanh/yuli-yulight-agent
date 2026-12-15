ALTER TABLE editor_account ADD COLUMN legacy_owner BOOLEAN NOT NULL DEFAULT FALSE;

-- V5 中待启用且已有资源归属的账号需要按原名保留。已启用账号保留原凭据和唯一登录键。
WITH historical_owners AS (
    SELECT owner_id FROM asset
    UNION SELECT owner_id FROM project
    UNION SELECT owner_id FROM edit_plan
    UNION SELECT owner_id FROM run
    UNION SELECT owner_id FROM request_deduplication
)
UPDATE editor_account account
SET legacy_owner = TRUE
FROM historical_owners owner
WHERE account.username = owner.owner_id AND account.login_key IS NULL;

CREATE INDEX editor_account_login_idx ON editor_account(login_key);
CREATE UNIQUE INDEX editor_account_new_login_uk ON editor_account(login_key) WHERE NOT legacy_owner;
ALTER TABLE editor_account DROP CONSTRAINT editor_account_login_key_key;
