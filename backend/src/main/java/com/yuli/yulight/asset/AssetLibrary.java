package com.yuli.yulight.asset;

import com.yuli.yulight.web.ApiException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 只查询已登记的本人素材，分类和收藏保存在素材上，不修改作品快照。 */
@Service
class AssetLibrary {
    private static final int PAGE_SIZE = 24;
    private static final String NAME = """
            COALESCE(library_name, original_filename, CASE library_source
                WHEN 'UPLOAD' THEN '上传图片'
                WHEN 'GENERATED' THEN '生成图片'
                ELSE '未命名素材' END)
            """.strip();
    private static final String ENTRY_COLUMNS = "id, width, height, original_filename, library_source, category, favorite, "
            + NAME + " AS name";
    private static final String OWNED_LIBRARY = "owner_id = ? AND library_source IS NOT NULL";

    private final JdbcTemplate jdbc;

    AssetLibrary(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    Page page(String owner, String query, String category, boolean uncategorized,
              boolean favoritesOnly, String before) {
        String words = validated(query, 120, "搜索词");
        String selectedCategory = validated(category, 40, "分类");
        if (uncategorized && !selectedCategory.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CATEGORY_FILTER", "请选择一个分类筛选条件");
        }
        String filter = String.join("\0", owner, words, selectedCategory,
                Boolean.toString(uncategorized), Boolean.toString(favoritesOnly));
        var sql = new StringBuilder("SELECT created_at, ").append(ENTRY_COLUMNS).append(" FROM asset WHERE ")
                .append(OWNED_LIBRARY);
        var args = new ArrayList<Object>();
        args.add(owner);
        if (!words.isEmpty()) {
            sql.append(" AND strpos(lower(").append(NAME).append("), lower(?)) > 0");
            args.add(words);
        }
        if (uncategorized) sql.append(" AND category IS NULL");
        if (!selectedCategory.isEmpty()) {
            sql.append(" AND category = ?");
            args.add(selectedCategory);
        }
        if (favoritesOnly) sql.append(" AND favorite");
        if (before != null && !before.isBlank()) {
            var cursor = Position.decode(filter, before);
            sql.append(" AND (created_at, id) < (?, ?)");
            args.add(cursor.createdAt());
            args.add(cursor.id());
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
        args.add(PAGE_SIZE + 1);
        var rows = jdbc.query(sql.toString(), (row, i) -> new Item(
                entry(row, i), row.getObject("created_at", OffsetDateTime.class)), args.toArray());
        var items = rows.stream().limit(PAGE_SIZE).map(Item::entry).toList();
        String next = null;
        if (rows.size() > PAGE_SIZE) {
            var last = rows.get(PAGE_SIZE - 1);
            next = new Position(last.createdAt(), last.entry().id()).encode(filter);
        }
        var categories = jdbc.queryForList("""
                SELECT DISTINCT category FROM asset
                WHERE owner_id = ? AND library_source IS NOT NULL AND category IS NOT NULL
                ORDER BY category
                """, String.class, owner);
        return new Page(items, next, categories);
    }

    Entry include(String owner, UUID id, String layerName) {
        String name = validated(layerName, 120, "素材名称");
        return jdbc.query("""
                UPDATE asset
                SET library_name = CASE WHEN library_source IS NULL THEN NULLIF(?, '') ELSE library_name END,
                    library_source = COALESCE(library_source, 'UNKNOWN')
                WHERE owner_id = ? AND id = ?
                RETURNING
                """ + ENTRY_COLUMNS, AssetLibrary::entry, name, owner, id).stream().findFirst()
                .orElseThrow(AssetLibrary::notFound);
    }

    Entry update(String owner, UUID id, Boolean favorite, String category) {
        if (favorite == null && category == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_ASSET_METADATA", "请指定要更新的收藏或分类");
        }
        String name = validated(category, 40, "分类");
        return jdbc.query("""
                UPDATE asset SET favorite = COALESCE(?, favorite),
                    category = CASE WHEN ? THEN NULLIF(?, '') ELSE category END
                WHERE id = ? AND
                """ + OWNED_LIBRARY + " RETURNING " + ENTRY_COLUMNS,
                AssetLibrary::entry, favorite, category != null, name, id, owner).stream().findFirst()
                .orElseThrow(AssetLibrary::notFound);
    }

    private static Entry entry(ResultSet row, int index) throws SQLException {
        UUID id = row.getObject("id", UUID.class);
        return new Entry(id, row.getInt("width"), row.getInt("height"), "/api/v1/assets/" + id + "/content",
                row.getString("name"), row.getString("original_filename"), row.getString("library_source"),
                row.getString("category"), row.getBoolean("favorite"));
    }

    private static String validated(String input, int max, String label) {
        String value = input == null ? "" : input.strip();
        if (value.codePointCount(0, value.length()) > max || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_ASSET_METADATA",
                    label + "不得超过 " + max + " 个字符或包含控制字符");
        }
        return value;
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "ASSET_NOT_FOUND", "素材不存在或尚未加入素材库");
    }

    record Entry(UUID id, int width, int height, String contentUrl, String name, String originalFilename,
                 String source, String category, boolean favorite) { }

    record Page(List<Entry> items, String nextCursor, List<String> categories) { }

    private record Item(Entry entry, OffsetDateTime createdAt) { }

    private record Position(OffsetDateTime createdAt, UUID id) {
        String encode(String filter) {
            String bound = createdAt.toInstant() + "|" + id;
            UUID fingerprint = UUID.nameUUIDFromBytes((filter + '\0' + bound).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString((bound + "|" + fingerprint).getBytes(StandardCharsets.US_ASCII));
        }

        static Position decode(String filter, String token) {
            if (token.length() <= 180) {
                try {
                    String[] parts = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.US_ASCII)
                            .split("\\|", -1);
                    if (parts.length == 3) {
                        var cursor = new Position(OffsetDateTime.parse(parts[0]), UUID.fromString(parts[1]));
                        if (cursor.encode(filter).equals(token)) return cursor;
                    }
                } catch (IllegalArgumentException | DateTimeException ignored) {
                    // 无效游标须从第一页重新查询。
                }
            }
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CURSOR", "素材游标无效，请从第一页重新查询");
        }
    }
}
