package com.yuli.yulight.asset;

import com.yuli.yulight.web.ApiException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/** 按素材对象记录账号容量，旧对象的空值在盘点后补齐。 */
final class StorageAccounting {
    private static final int INVENTORY_BATCH = 8;

    private final JdbcTemplate jdbc;
    private final AssetStorage storage;
    private final boolean enforced;
    private final long limitBytes;

    StorageAccounting(JdbcTemplate jdbc, AssetStorage storage, boolean enforced, long limitBytes) {
        if (limitBytes < 1) {
            throw new IllegalArgumentException("yulight.usage.storage-limit-bytes 必须为正数");
        }
        this.jdbc = jdbc;
        this.storage = storage;
        this.enforced = enforced;
        this.limitBytes = limitBytes;
    }

    AssetService.StorageView usage(String owner) {
        return jdbc.queryForObject("""
                SELECT COALESCE(sum(byte_size), 0) AS bytes, count(*) AS assets,
                       count(*) FILTER (WHERE byte_size IS NULL) AS unknown
                FROM asset WHERE owner_id = ?
                """, (row, index) -> new AssetService.StorageView(
                row.getLong("bytes"), row.getLong("assets"), row.getLong("unknown"), limitBytes, enforced), owner);
    }

    void requireRoom(String owner) {
        if (enforced) checkCapacity(usage(owner), 1);
    }

    // 调用方必须在同一事务内写入素材元数据，保证两个并发写入不会同时通过容量检查。
    void requireWriteCapacity(String owner, long bytes) {
        if (!enforced) return;
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                (row, index) -> true, "asset-storage:" + owner);
        checkCapacity(usage(owner), bytes);
    }

    private void checkCapacity(AssetService.StorageView current, long bytes) {
        if (current.unknown() > 0) {
            throw new ApiException(HttpStatus.INSUFFICIENT_STORAGE, "STORAGE_INVENTORY_REQUIRED",
                    "已有素材尚未盘点，请联系管理员核对存储用量。");
        }
        if (bytes > limitBytes - current.bytes()) {
            throw new ApiException(HttpStatus.INSUFFICIENT_STORAGE, "STORAGE_LIMIT_REACHED",
                    "账号存储额度不足，请联系管理员。");
        }
    }

    AssetService.Inventory inventory(String owner, UUID after) {
        var rows = jdbc.query("""
                SELECT id, object_key FROM asset
                WHERE owner_id = ? AND byte_size IS NULL
                  AND (CAST(? AS uuid) IS NULL OR id > CAST(? AS uuid))
                ORDER BY id LIMIT ?
                """, (row, index) -> new Item(row.getObject("id", UUID.class), row.getString("object_key")),
                owner, after, after, INVENTORY_BATCH + 1);
        int scanned = Math.min(rows.size(), INVENTORY_BATCH);
        int measured = 0;
        for (Item item : rows.subList(0, scanned)) {
            long size;
            try {
                size = storage.size(item.key());
            } catch (RuntimeException ex) {
                // 单个对象读取失败时保留未知值，可以继续盘点后续素材。
                continue;
            }
            if (size <= 0) continue;
            jdbc.update("""
                    UPDATE asset SET byte_size = ?
                    WHERE owner_id = ? AND id = ? AND object_key = ? AND byte_size IS NULL
                    """, size, owner, item.id(), item.key());
            measured++;
        }
        UUID next = rows.size() > scanned ? rows.get(scanned - 1).id() : null;
        return new AssetService.Inventory(scanned, measured, scanned - measured, next);
    }

    private record Item(UUID id, String key) {
    }
}
