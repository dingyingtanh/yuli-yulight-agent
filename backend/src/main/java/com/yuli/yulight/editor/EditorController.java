package com.yuli.yulight.editor;

import com.yuli.yulight.web.ApiException;
import com.yuli.yulight.web.IdempotencyService;
import java.net.URI;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 提供项目管理、画布读取及历史操作。 */
@RestController
@RequestMapping("/api/v1/projects")
class EditorController {

    private final EditorService editor;
    private final IdempotencyService idempotency;

    EditorController(EditorService editor, IdempotencyService idempotency) {
        this.editor = editor;
        this.idempotency = idempotency;
    }

    /** 使用当前用户的素材创建画布，重复提交同一请求时返回原有项目。 */
    @PostMapping
    ResponseEntity<ProjectView> create(Principal user, @RequestBody CreateProject request,
                                      @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        String owner = user.getName();
        ProjectView project = idempotency.execute(owner, "projects", key, request, ProjectView.class,
                () -> editor.create(owner, request.assetId(), request.title()));
        return ResponseEntity.created(URI.create("/api/v1/projects/" + project.id())).body(project);
    }

    /** 列出当前账号最近编辑的项目。 */
    @GetMapping
    List<ProjectView> list(Principal user) {
        return editor.list(user.getName());
    }

    /**
     * 按名称子串搜索当前账号未删除的作品。limit 默认为 20，范围 1 至 50。
     * 首次查询省略 before，后续使用相同 query 和上页的 nextCursor，参数无效时返回 400。
     */
    @GetMapping("/page")
    ProjectPage page(Principal user, @RequestParam(defaultValue = "") String query,
                     @RequestParam(required = false) String before, @RequestParam(defaultValue = "20") int limit) {
        return editor.page(user.getName(), query, before, limit);
    }

    /** 读取当前项目的画布快照和修订号。 */
    @GetMapping("/{projectId}")
    ProjectView get(Principal user, @PathVariable UUID projectId) {
        return editor.get(user.getName(), projectId);
    }

    /** 按 baseRevision 重命名自己的作品。名称无效返回 422，修订号变化或任务未结束返回 409。 */
    @PostMapping("/{projectId}/rename")
    ProjectView rename(Principal user, @PathVariable UUID projectId, @RequestBody RenameProject request,
                       @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        String owner = user.getName();
        return idempotency.execute(owner, "projects/" + projectId + "/rename", key, request, ProjectView.class,
                () -> editor.rename(owner, projectId, request.baseRevision(), request.title()));
    }

    /** 按用户确认的修订号删除自己的作品。成功返回 204，版本变化或编辑任务未结束时返回 409。 */
    @DeleteMapping("/{projectId}")
    ResponseEntity<Void> delete(Principal user, @PathVariable UUID projectId, @RequestParam long baseRevision) {
        editor.delete(user.getName(), projectId, baseRevision);
        return ResponseEntity.noContent().build();
    }

    /** 将指定素材放到项目的最上层。 */
    @PostMapping("/{projectId}/layers")
    ProjectView addLayer(Principal user, @PathVariable UUID projectId, @RequestBody AddLayer request,
                         @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        String owner = user.getName();
        return idempotency.execute(owner, "projects/" + projectId + "/layers", key, request, ProjectView.class,
                () -> editor.addLayer(owner, projectId, request.baseRevision(), request.assetId(), request.name()));
    }

    /** 在指定修订号执行一次撤销或重做。 */
    @PostMapping("/{projectId}/history-actions")
    ProjectView history(Principal user, @PathVariable UUID projectId, @RequestBody HistoryAction request,
                        @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        if (request.action() == null || request.baseRevision() < 1) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_HISTORY_ACTION", "请提供历史操作和起始修订号");
        }
        String owner = user.getName();
        return idempotency.execute(owner, "projects/" + projectId + "/history-actions", key, request,
                ProjectView.class, () -> editor.history(owner, projectId, request.baseRevision(), request.action() == Action.UNDO));
    }

    record CreateProject(UUID assetId, String title) {
    }

    record RenameProject(long baseRevision, String title) {
    }

    record AddLayer(UUID assetId, long baseRevision, String name) {
    }

    record HistoryAction(long baseRevision, Action action) {
    }

    enum Action {
        UNDO, REDO
    }
}
