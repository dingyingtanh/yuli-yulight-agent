package com.yuli.yulight.editor;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.web.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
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

    private static final int MAX_LAYERS = 32;
    private static final String PROJECT_ORDER = " ORDER BY p.updated_at DESC, p.id ASC";
    private static final String PROJECT_QUERY = """
            SELECT p.id, p.title, p.revision, p.updated_at, p.head_version_id, v.previous_version_id, v.document,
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
        var document = new CanvasDocument(CanvasDocument.CURRENT_SCHEMA, asset.width(), asset.height(),
                List.of(new Layer(UUID.randomUUID(), assetId, "原始图片", 0, 0, 0, true)));
        return createProject(owner, projectTitle, document, new Origin("CREATE"));
    }

    /** 复制已按作品归属读取的快照。副本仅共享素材，拥有独立的作品、版本和撤销路径。 */
    @Transactional
    ProjectView copy(String owner, UUID projectId, long expectedRevision, VersionPage.Item selected, String title) {
        lockAtRevision(owner, projectId, expectedRevision);
        return createProject(owner, validTitle(title), prepareDocument(owner, selected.document()), new Origin("COPY"));
    }

    private ProjectView createProject(String owner, String projectTitle, CanvasDocument document, Origin origin) {
        UUID projectId = UUID.randomUUID();
        jdbc.update("INSERT INTO project(id, owner_id, title, revision) VALUES (?, ?, ?, 1)",
                projectId, owner, projectTitle);
        UUID versionId = saveVersion(projectId, null, document, origin);
        jdbc.update("UPDATE project SET head_version_id = ? WHERE id = ?", versionId, projectId);
        return new ProjectView(projectId, projectTitle, 1, document, false, false);
    }

    /** 读取当前用户的项目及其最新画布。 */
    public ProjectView get(String owner, UUID projectId) {
        return load(owner, projectId, false).view();
    }

    /** 列出当前用户最近编辑的项目。 */
    public List<ProjectView> list(String owner) {
        return jdbc.query(PROJECT_QUERY + PROJECT_ORDER + " LIMIT 100",
                (row, index) -> read(row).view(), owner);
    }

    /** 按最近编辑时间分页搜索本人的作品。名称按字面忽略大小写匹配，游标仅供同一账号和查询词使用。 */
    public ProjectPage page(String owner, String query, String before, int limit) {
        if (limit < 1 || limit > 50) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_LIMIT", "每页作品数应为 1 至 50");
        }
        String term = query == null ? "" : query;
        if (term.indexOf('\0') >= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "作品查询词不合法");
        }
        var sql = new StringBuilder(PROJECT_QUERY);
        var args = new ArrayList<Object>();
        args.add(owner);
        if (!term.isEmpty()) {
            sql.append(" AND strpos(lower(p.title), lower(?)) > 0");
            args.add(term);
        }
        if (before != null) {
            var cursor = ProjectCursor.decode(owner, term, before);
            // 时间倒序、ID 正序，时间相同时仅取 ID 大于上页末项的作品。
            sql.append(" AND p.updated_at <= ? AND (p.updated_at < ? OR p.id > ?)");
            args.add(cursor.updatedAt());
            args.add(cursor.updatedAt());
            args.add(cursor.id());
        }
        sql.append(PROJECT_ORDER).append(" LIMIT ?");
        args.add(limit + 1);
        var rows = jdbc.query(sql.toString(), (row, index) -> read(row), args.toArray());
        String nextCursor = null;
        if (rows.size() > limit) {
            var last = rows.get(limit - 1);
            nextCursor = new ProjectCursor(last.updatedAt(), last.view().id()).encode(owner, term);
        }
        return new ProjectPage(rows.stream().limit(limit).map(CurrentProject::view).toList(), nextCursor);
    }

    /** 在调用方事务内锁定当前用户的作品并检查版本，使编辑任务入队与删除互斥。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProjectView lockAtRevision(String owner, UUID projectId, long expectedRevision) {
        return lockCurrent(owner, projectId, expectedRevision).view();
    }

    private CurrentProject lockCurrent(String owner, UUID projectId, long expectedRevision) {
        var current = load(owner, projectId, true);
        checkRevision(expectedRevision, current.view().revision());
        return current;
    }

    /**
     * 仅允许本人在修订号匹配且作品空闲时更名，名称去除首尾空白后为 1 至 120 个字符。
     * 改名递增修订号，保留当前画布及其撤销、重做路径。名称相同时直接返回原作品。
     */
    @Transactional
    public ProjectView rename(String owner, UUID projectId, long expectedRevision, String title) {
        var project = lockAtRevision(owner, projectId, expectedRevision);
        requireIdle(projectId, "重命名");
        String name = validTitle(title);
        if (name.equals(project.title())) {
            return project;
        }
        jdbc.update("""
                UPDATE project SET title = ?, revision = revision + 1, updated_at = CURRENT_TIMESTAMP WHERE id = ?
                """, name, projectId);
        return new ProjectView(projectId, name, expectedRevision + 1, project.document(), project.canUndo(), project.canRedo());
    }

    private static String validTitle(String title) {
        String name = title == null ? "" : title.strip();
        if (name.isEmpty() || name.length() > 120 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_TITLE", "请输入 1 至 120 个字符的作品名称，不含控制字符");
        }
        return name;
    }

    /** 逻辑删除当前用户的作品，保留历史和可被其他作品引用的素材。编辑任务执行期间禁止删除。 */
    @Transactional
    public void delete(String owner, UUID projectId, long expectedRevision) {
        lockAtRevision(owner, projectId, expectedRevision);
        requireIdle(projectId, "删除");
        // 已提交的作品没有当前版本时视为已删除，列表、读取和后续编辑都通过 PROJECT_QUERY 排除它。
        moveHead(projectId, null);
    }

    private void requireIdle(UUID projectId, String action) {
        Boolean busy = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM run WHERE project_id = ? AND status IN ('QUEUED', 'RUNNING'))
                """, Boolean.class, projectId);
        if (Boolean.TRUE.equals(busy)) {
            throw new ApiException(HttpStatus.CONFLICT, "PROJECT_BUSY", "作品正在编辑，请等待任务结束或取消任务后再" + action);
        }
    }

    /** 仅在本人作品修订号仍匹配时保存画布，冲突返回 409。 */
    @Transactional
    public ProjectView commit(String owner, UUID projectId, long expectedRevision, CanvasDocument document) {
        return append(owner, lockCurrent(owner, projectId, expectedRevision), document, new Origin("MANUAL"));
    }

    /**
     * 在任务事务中保存本人作品的工具输出与来源。手动工具的 planRunId 为空，Agent 步骤按运行 ID 和从 1 开始的序号记录。
     * 作品不可用返回 404，修订号冲突返回 409，文档不合法返回 422。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProjectView commitStep(String owner, UUID projectId, long expectedRevision, CanvasDocument document,
                                  String toolId, UUID planRunId, int stepNumber) {
        var origin = planRunId == null ? new Origin("MANUAL", toolId, null, null)
                : new Origin("AGENT", toolId, planRunId, stepNumber);
        return append(owner, lockCurrent(owner, projectId, expectedRevision), document, origin);
    }

    /** 恢复已按作品归属读取的快照。新版本以上一刻的当前画布为前驱，一次撤销即可回到恢复前。 */
    @Transactional
    ProjectView restore(String owner, UUID projectId, long expectedRevision, VersionPage.Item selected) {
        var current = lockCurrent(owner, projectId, expectedRevision);
        requireIdle(projectId, "恢复");
        if (selected.id().equals(current.headVersionId())) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CURRENT", "所选版本已是当前版本");
        }
        return append(owner, current, selected.document(), new Origin("RESTORE"));
    }

    private ProjectView append(String owner, CurrentProject current, CanvasDocument document, Origin origin) {
        var project = current.view();
        document = prepareDocument(owner, document);
        UUID nextVersion = saveVersion(project.id(), current.headVersionId(), document, origin);
        jdbc.update("DELETE FROM project_redo WHERE project_id = ?", project.id());
        moveHead(project.id(), nextVersion);
        return new ProjectView(project.id(), project.title(), project.revision() + 1, document, true, false);
    }

    private CanvasDocument prepareDocument(String owner, CanvasDocument document) {
        requireValidDocument(owner, document);
        // 旧快照只在写入下一版本时升级。撤销仍能还原原始版本 1 文档。
        if (document.schemaVersion() == 1) {
            return new CanvasDocument(CanvasDocument.CURRENT_SCHEMA, document.width(), document.height(), document.layers());
        }
        return document;
    }

    /** 将当前用户的素材添加到画布最上层，并保存一个新版本。 */
    @Transactional
    public ProjectView addLayer(String owner, UUID projectId, long expectedRevision, UUID assetId, String name) {
        var current = lockCurrent(owner, projectId, expectedRevision);
        var document = current.view().document();
        if (document.layers().size() >= MAX_LAYERS || assetId == null || (name != null && name.length() > 120)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_LAYER", "请选择素材，画布最多包含 32 个图层");
        }
        assets.get(owner, assetId);
        var layers = new ArrayList<>(document.layers());
        layers.add(new Layer(UUID.randomUUID(), assetId, name == null || name.isBlank() ? "图片图层" : name.strip(),
                0, 0, 0, true));
        return append(owner, current, new CanvasDocument(document.schemaVersion(), document.width(), document.height(), layers),
                new Origin("ADD_LAYER"));
    }

    /** 锁定本人空闲作品，在一次可撤销提交中隐藏原层，并在其上依次插入可选背景和主体。 */
    @Transactional
    ProjectView applyCutout(String owner, UUID projectId, Cutout cutout, byte[] mask) {
        var current = lockCurrent(owner, projectId, cutout.baseRevision());
        requireIdle(projectId, "采纳主体");
        var document = current.view().document();
        if (document.layers().size() + (cutout.hasBackground() ? 2 : 1) > MAX_LAYERS) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "LAYER_LIMIT_REACHED", "画布最多包含 32 个图层");
        }
        Layer source = document.layers().stream().filter(layer -> layer.id().equals(cutout.layerId()))
                .findFirst().orElseThrow(() ->
                        new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "LAYER_NOT_FOUND", "目标图层已不存在"));
        if (cutout.backgroundAssetId() != null) {
            assets.get(owner, cutout.backgroundAssetId());
        }
        Layer subject = cutout.createSubject(assets, owner, source, mask);
        var layers = new ArrayList<>(document.layers());
        int index = layers.indexOf(source);
        layers.set(index, source.withVisibility(false));
        if (cutout.hasBackground()) {
            layers.add(++index, cutout.createBackground(assets, owner, document));
        }
        layers.add(index + 1, subject);
        return append(owner, current, new CanvasDocument(document.schemaVersion(), document.width(), document.height(), layers),
                new Origin("CUTOUT"));
    }

    /** 在本人作品的原修订上采纳已校验的框选候选。保留图层属性和前一快照，修订变化或编辑占用返回 409。 */
    @Transactional
    public ProjectView applyRegion(String owner, UUID projectId, UUID runId, RegionEdit request, UUID candidate) {
        var current = lockCurrent(owner, projectId, request.baseRevision());
        requireIdle(projectId, "采纳框选结果");
        var document = current.view().document();
        var source = request.target(document);
        var layers = new ArrayList<>(document.layers());
        layers.set(layers.indexOf(source), source.withAsset(candidate, source.x(), source.y()));
        var next = new CanvasDocument(document.schemaVersion(), document.width(), document.height(), layers);
        return append(owner, current, next, new Origin("REGION_" + request.operation(), null, runId, null));
    }

    /** 在当前历史分支撤销或重做一次，每次成功时修订号仍然递增。 */
    @Transactional
    public ProjectView history(String owner, UUID projectId, long expectedRevision, boolean undo) {
        var current = lockCurrent(owner, projectId, expectedRevision);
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
        return new CurrentProject(view, row.getObject("head_version_id", UUID.class), previousVersion,
                row.getObject("updated_at", OffsetDateTime.class));
    }

    private void requireValidDocument(String owner, CanvasDocument document) {
        if (document == null || document.schemaVersion() < 1 || document.schemaVersion() > CanvasDocument.CURRENT_SCHEMA
                || document.width() < 1
                || document.height() < 1 || document.layers().isEmpty() || document.layers().size() > MAX_LAYERS) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_DOCUMENT", "画布文档不合法");
        }
        var layerIds = new HashSet<UUID>();
        for (Layer layer : document.layers()) {
            if (layer.id() == null || layer.assetId() == null || !layerIds.add(layer.id()) || layer.name() == null
                    || !Double.isFinite(layer.x()) || !Double.isFinite(layer.y()) || !Double.isFinite(layer.rotation())
                    || !(layer.scaleX() >= 0.01 && layer.scaleX() <= 100)
                    || !(layer.scaleY() >= 0.01 && layer.scaleY() <= 100)
                    || !(layer.opacity() >= 0 && layer.opacity() <= 1)) {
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

    private UUID saveVersion(UUID projectId, UUID previousVersion, CanvasDocument document, Origin origin) {
        UUID versionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO project_version(id, project_id, previous_version_id, document, source, tool_id, run_id, step_number)
                VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?)
                """, versionId, projectId, previousVersion, mapper.writeValueAsString(document),
                origin.source(), origin.toolId(), origin.runId(), origin.stepNumber());
        return versionId;
    }

    private void moveHead(UUID projectId, UUID targetVersion) {
        jdbc.update("""
                UPDATE project
                SET revision = revision + 1, head_version_id = ?, updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """, targetVersion, projectId);
    }

    private record CurrentProject(ProjectView view, UUID headVersionId, UUID previousVersionId, OffsetDateTime updatedAt) {
    }

    private record Origin(String source, String toolId, UUID runId, Integer stepNumber) {
        private Origin(String source) {
            this(source, null, null, null);
        }
    }

    private record RedoPointer(long position, UUID versionId) {
    }
}
