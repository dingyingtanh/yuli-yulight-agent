-- 原尺寸和散列值无法推算已保存对象的大小，旧素材留待盘点。
ALTER TABLE asset ADD COLUMN byte_size BIGINT CHECK (byte_size > 0);

CREATE INDEX asset_storage_owner_idx ON asset (owner_id, id) INCLUDE (byte_size);
