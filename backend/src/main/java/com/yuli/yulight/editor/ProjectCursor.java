package com.yuli.yulight.editor;

import com.yuli.yulight.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/** 保存翻页时的排序边界，不依赖上页最后一条作品之后的更新时间或删除状态。 */
record ProjectCursor(OffsetDateTime updatedAt, UUID id) {

    String encode(String owner, String query) {
        String position = updatedAt.toInstant() + "|" + id;
        // 指纹用于识别误用的游标。每次查询仍由 SQL 按登录账号限制作品归属。
        UUID fingerprint = UUID.nameUUIDFromBytes((owner + '\0' + query + '\0' + position).getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((position + "|" + fingerprint).getBytes(StandardCharsets.US_ASCII));
    }

    static ProjectCursor decode(String owner, String query, String token) {
        try {
            String data = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.US_ASCII);
            String[] parts = data.split("\\|", -1);
            if (parts.length == 3) {
                var cursor = new ProjectCursor(OffsetDateTime.parse(parts[0]), UUID.fromString(parts[1]));
                if (cursor.encode(owner, query).equals(token)) {
                    return cursor;
                }
            }
        } catch (IllegalArgumentException | DateTimeException ignored) {
            // 解码错误和不匹配的查询条件使用相同的对外错误。
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "作品游标无效，请从第一页重新查询");
    }
}
