package com.yuli.yulight.web;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Supplier;

/** 在数据库事务内记录重复提交并回放已经创建的资源。 */
@Service
public class IdempotencyService {

    private final JdbcTemplate database;
    private final ObjectMapper json;

    IdempotencyService(JdbcTemplate database, ObjectMapper json) {
        this.database = database;
        this.json = json;
    }

    /** 执行写操作。相同键和请求内容复用首个响应，相同键的不同请求返回冲突。 */
    @Transactional
    public <T> T execute(String owner, String scope, String key, Object body, Class<T> responseType,
                         Supplier<T> operation) {
        if (key == null || key.isBlank()) {
            return operation.get();
        }
        requireKey(key);
        String hash = digest(json.writeValueAsBytes(body));
        int created = database.update("""
                INSERT INTO request_deduplication(owner_id, scope, request_key, payload_sha)
                VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, owner, scope, key, hash);
        if (created == 0) {
            var saved = database.queryForObject("""
                    SELECT payload_sha, response::text FROM request_deduplication
                    WHERE owner_id = ? AND scope = ? AND request_key = ?
                    """, (result, row) -> new SavedResponse(result.getString(1), result.getString(2)), owner, scope, key);
            if (saved == null || !saved.hash().equals(hash)) {
                throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED", "同一提交键的请求内容不同");
            }
            return json.readValue(saved.response(), responseType);
        }
        T response = operation.get();
        database.update("""
                UPDATE request_deduplication SET response = CAST(? AS jsonb)
                WHERE owner_id = ? AND scope = ? AND request_key = ?
                """, json.writeValueAsString(response), owner, scope, key);
        return response;
    }

    /** 在调用外部服务前只读查询已经提交的响应。相同键对应不同内容时返回 409。 */
    @Transactional(readOnly = true)
    public <T> Optional<T> completed(String owner, String scope, String key, Object body, Class<T> responseType) {
        if (key == null || key.isBlank()) return Optional.empty();
        requireKey(key);
        var matches = database.query("""
                SELECT payload_sha, response::text FROM request_deduplication
                WHERE owner_id = ? AND scope = ? AND request_key = ?
                """, (row, index) -> new SavedResponse(row.getString(1), row.getString(2)), owner, scope, key);
        if (matches.isEmpty()) return Optional.empty();
        var saved = matches.getFirst();
        if (!saved.hash().equals(digest(json.writeValueAsBytes(body)))) {
            throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED", "同一提交键的请求内容不同");
        }
        return Optional.of(json.readValue(saved.response(), responseType));
    }

    private static void requireKey(String key) {
        if (!key.matches("[A-Za-z0-9_.:-]{1,128}")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY", "幂等键格式不正确");
        }
    }

    private String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private record SavedResponse(String hash, String response) { }
}
