package com.yuli.yulight.editor;

import com.yuli.yulight.web.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 只读作品的全部快照，包括撤销后保留的历史分支。 */
@Service
class VersionService {

    private static final String VERSION_QUERY = """
            SELECT v.id, v.created_at, v.document, v.source, v.tool_id, v.run_id, v.step_number,
                   first_step.previous_version_id AS task_base_version_id
            FROM project_version v
            JOIN project p ON p.id = v.project_id
            LEFT JOIN project_version first_step ON first_step.project_id = v.project_id
                AND first_step.run_id = v.run_id AND first_step.step_number = 1
            WHERE p.owner_id = ? AND p.id = ? AND p.head_version_id IS NOT NULL
            """;
    private static final String ORDER = " ORDER BY v.created_at DESC, v.id DESC LIMIT ?";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    VersionService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** 分页读取本人未删除的作品。使用同一数据库快照，避免读取当前指针和历史之间有新提交。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public VersionPage page(String owner, UUID projectId, String before, int limit) {
        if (limit < 1 || limit > 50) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_LIMIT", "每页版本数应为 1 至 50");
        }
        var head = jdbc.query("""
                SELECT revision, head_version_id FROM project
                WHERE owner_id = ? AND id = ? AND head_version_id IS NOT NULL
                """, (row, index) -> new Head(row.getLong("revision"), row.getObject("head_version_id", UUID.class)),
                owner, projectId).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "项目不存在"));

        // 用作品搜索不允许的分隔符区分两种游标，防止查询词和作品 ID 恰好相同。
        String scope = "versions\0" + projectId;
        var cursor = before == null ? null : ProjectCursor.decode(owner, scope, before);
        var rows = cursor == null
                ? jdbc.query(VERSION_QUERY + ORDER, this::read, owner, projectId, limit + 1)
                : jdbc.query(VERSION_QUERY + " AND (v.created_at, v.id) < (?, ?)" + ORDER, this::read,
                        owner, projectId, cursor.updatedAt(), cursor.id(), limit + 1);
        String nextCursor = null;
        if (rows.size() > limit) {
            var last = rows.get(limit - 1);
            nextCursor = new ProjectCursor(last.createdAt(), last.id()).encode(owner, scope);
        }
        return new VersionPage(head.revision(), head.id(), rows.stream().limit(limit).toList(), nextCursor);
    }

    /** 校验快照、作品和当前账号的关联，作品已删除、无权读取或版本不存在统一返回 404。 */
    VersionPage.Item get(String owner, UUID projectId, UUID versionId) {
        return jdbc.query(VERSION_QUERY + " AND v.id = ?", this::read, owner, projectId, versionId)
                .stream().findFirst().orElseThrow(
                        () -> new ApiException(HttpStatus.NOT_FOUND, "VERSION_NOT_FOUND", "历史版本不存在"));
    }

    private VersionPage.Item read(ResultSet row, int index) throws SQLException {
        return new VersionPage.Item(row.getObject("id", UUID.class), row.getObject("created_at", OffsetDateTime.class),
                mapper.readValue(row.getString("document"), CanvasDocument.class), row.getString("source"),
                row.getString("tool_id"), row.getObject("run_id", UUID.class), row.getObject("step_number", Integer.class),
                row.getObject("task_base_version_id", UUID.class));
    }

    private record Head(long revision, UUID id) { }
}
