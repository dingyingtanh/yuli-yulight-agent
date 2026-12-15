package com.yuli.yulight.editor;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.web.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 管理当前画布和不可变历史，所有版本写入按项目和修订号实行并发控制。 */
@Service
public class EditorService {

    private static final int SCHEMA_VERSION = 1;
    private static final String PROJECT_QUERY = """
            SELECT p.id, p.title, p.revision, p.head_version_id, v.previous_version_id, v.document,
                   EXISTS (SELECT 1 FROM project_redo r WHERE r.project_id = p.id) AS can_redo
            FROM project p
            JOIN project_version v ON v.project_id = p.id AND v.id = p.head_version_id
            WHERE p.owner_id = ?
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final AssetService assets;

    EditorService(JdbcTemplate jdbc, ObjectMapper mapper, AssetService assets) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.assets = assets;
    }

    /** 从当前用户的素材创建一张仅含原始图片图层的画布。 */
    @Transactional
    public ProjectView create(String owner, UUID assetId, String title) {
        if (assetId == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_ASSET", "请选择初始素材");
        }
        String projectTitle = title == null || title.isBlank() ? "未命名项目" : title.strip();
        if (projectTitle.length() > 120) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_TITLE", "项目名称不得超过 120 个字符");
        }
        var asset = assets.get(owner, assetId);
        UUID projectId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        var document = new CanvasDocument(SCHEMA_VERSION, asset.width(), asset.height(),
                List.of(new Layer(UUID.randomUUID(), assetId, "原始图片", 0, 0, 0, true)));
        jdbc.update("INSERT INTO project(id, owner_id, title, revision) VALUES (?, ?, ?, 1)",
                projectId, owner, projectTitle);
        saveVersion(projectId, versionId, null, document);
        jdbc.update("UPDATE project SET head_version_id = ? WHERE id = ?", versionId, projectId);
        return new ProjectView(projectId, projectTitle, 1, document, false, false);
    }

    /** 读取当前用户的项目及其最新画布。 */
    public ProjectView get(String owner, UUID projectId) {
        return load(owner, projectId, false).view();
    }

    /** 列出当前用户最近编辑的项目。 */
    public List<ProjectView> list(String owner) {
        return jdbc.query(PROJECT_QUERY + " ORDER BY p.updated_at DESC, p.id LIMIT 100",
                (row, index) -> read(row).view(), owner);
    }

    /** 在调用方事务内锁定当前用户的作品并检查版本，使编辑任务入队与删除互斥。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProjectView lockAtRevision(String owner, UUID projectId, long expectedRevision) {
        ProjectView project = load(owner, projectId, true).view();
        checkRevision(expectedRevision, project.revision());
        return project;
    }

    /** 逻辑删除当前用户的作品，保留历史和可被其他作品引用的素材。编辑任务执行期间禁止删除。 */
    @Transactional
    public void delete(String owner, UUID projectId, long expectedRevision) {
        lockAtRevision(owner, projectId, expectedRevision);
        Boolean busy = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM run WHERE project_id = ? AND status IN ('QUEUED', 'RUNNING'))
                """, Boolean.class, projectId);
        if (Boolean.TRUE.equals(busy)) {
            throw new ApiException(HttpStatus.CONFLICT, "PROJECT_BUSY", "作品正在编辑，请等待任务结束或取消任务后再删除");
        }
        // 已提交的作品没有当前版本时视为已删除，列表、读取和后续编辑都通过 PROJECT_QUERY 排除它。
        moveHead(projectId, null);
    }

    /** 仅在修订号仍匹配时保存画布。事务可与任务提交及事件写入合并。 */
    @Transactional
    public ProjectView commit(String owner, UUID projectId, long expectedRevision, CanvasDocument document) {
        CurrentProject current = load(owner, projectId, true);
        checkRevision(expectedRevision, current.view().revision());
        requireValidDocument(owner, document);
        UUID nextVersion = UUID.randomUUID();
        saveVersion(projectId, nextVersion, current.headVersionId(), document);
        jdbc.update("DELETE FROM project_redo WHERE project_id = ?", projectId);
        moveHead(projectId, nextVersion);
        return new ProjectView(projectId, current.view().title(), expectedRevision + 1, document, true, false);
    }

    /** 将当前用户的素材添加到画布最上层，并保存一个新版本。 */
    @Transactional
    public ProjectView addLayer(String owner, UUID projectId, long expectedRevision, UUID assetId, String name) {
        var project = get(owner, projectId);
        checkRevision(expectedRevision, project.revision());
        if (project.document().layers().size() >= 32 || assetId == null || (name != null && name.length() > 120)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_LAYER", "请选择素材，画布最多包含 32 个图层");
        }
        assets.get(owner, assetId);
        var document = project.document();
        var layers = new ArrayList<>(document.layers());
        layers.add(new Layer(UUID.randomUUID(), assetId, name == null || name.isBlank() ? "图片图层" : name.strip(),
                0, 0, 0, true));
        return commit(owner, projectId, expectedRevision,
                new CanvasDocument(document.schemaVersion(), document.width(), document.height(), layers));
    }

    /** 在当前历史分支撤销或重做一次，每次成功时修订号仍然递增。 */
    @Transactional
    public ProjectView history(String owner, UUID projectId, long expectedRevision, boolean undo) {
        CurrentProject current = load(owner, projectId, true);
        checkRevision(expectedRevision, current.view().revision());
        if (undo) {
            if (current.previousVersionId() == null) {
                throw new ApiException(HttpStatus.CONFLICT, "NO_UNDO", "没有可撤销的修改");
            }
            jdbc.update("INSERT INTO project_redo(project_id, version_id, position) VALUES (?, ?, ?)",
                    projectId, current.headVersionId(), expectedRevision);
            moveHead(projectId, current.previousVersionId());
        } else {
            RedoPointer pointer = jdbc.query("""
                    SELECT position, version_id FROM project_redo
                    WHERE project_id = ? ORDER BY position DESC LIMIT 1
                    """, (row, index) -> new RedoPointer(row.getLong("position"), row.getObject("version_id", UUID.class)),
                    projectId).stream().findFirst()
                    .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "NO_REDO", "没有可重做的修改"));
            jdbc.update("DELETE FROM project_redo WHERE project_id = ? AND position = ?", projectId, pointer.position());
            moveHead(projectId, pointer.versionId());
        }
        return get(owner, projectId);
    }

    private CurrentProject load(String owner, UUID projectId, boolean lock) {
        if (lock) {
            var locked = jdbc.queryForList("SELECT id FROM project WHERE id = ? AND owner_id = ? FOR UPDATE",
                    UUID.class, projectId, owner);
            if (locked.isEmpty()) {
                throw projectNotFound();
            }
        }
        return jdbc.query(PROJECT_QUERY + " AND p.id = ?", (row, index) -> read(row), owner, projectId)
                .stream().findFirst().orElseThrow(EditorService::projectNotFound);
    }

    private CurrentProject read(ResultSet row) throws SQLException {
        UUID previousVersion = row.getObject("previous_version_id", UUID.class);
        var view = new ProjectView(row.getObject("id", UUID.class), row.getString("title"), row.getLong("revision"),
                mapper.readValue(row.getString("document"), CanvasDocument.class), previousVersion != null,
                row.getBoolean("can_redo"));
        return new CurrentProject(view, row.getObject("head_version_id", UUID.class), previousVersion);
    }

    private void requireValidDocument(String owner, CanvasDocument document) {
        if (document == null || document.schemaVersion() != SCHEMA_VERSION || document.width() < 1
                || document.height() < 1 || document.layers().isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_DOCUMENT", "画布文档不合法");
        }
        var layerIds = new HashSet<UUID>();
        for (Layer layer : document.layers()) {
            if (layer.id() == null || layer.assetId() == null || !layerIds.add(layer.id()) || layer.name() == null
                    || !Double.isFinite(layer.x()) || !Double.isFinite(layer.y()) || !Double.isFinite(layer.rotation())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_LAYER", "图层数据不合法");
            }
            assets.get(owner, layer.assetId());
        }
    }

    private static void checkRevision(long expected, long actual) {
        if (expected != actual) {
            throw new ApiException(HttpStatus.CONFLICT, "REVISION_CONFLICT", "画布已更新，请刷新后重新操作",
                    Map.of("revision", actual));
        }
    }

    private static ApiException projectNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "PROJECT_NOT_FOUND", "项目不存在");
    }

    private void saveVersion(UUID projectId, UUID versionId, UUID previousVersion, CanvasDocument document) {
        jdbc.update("""
                INSERT INTO project_version(id, project_id, previous_version_id, document)
                VALUES (?, ?, ?, CAST(? AS jsonb))
                """, versionId, projectId, previousVersion, mapper.writeValueAsString(document));
    }

    private void moveHead(UUID projectId, UUID targetVersion) {
        jdbc.update("""
                UPDATE project
                SET revision = revision + 1, head_version_id = ?, updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """, targetVersion, projectId);
    }

    private record CurrentProject(ProjectView view, UUID headVersionId, UUID previousVersionId) {
    }

    private record RedoPointer(long position, UUID versionId) {
    }
}
