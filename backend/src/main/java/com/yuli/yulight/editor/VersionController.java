package com.yuli.yulight.editor;

import com.yuli.yulight.web.IdempotencyService;
import java.net.URI;
import java.security.Principal;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 历史版本的读取和写入只对作品本人开放。回放重复提交前同样检查作品、版本归属和删除状态。 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/versions")
class VersionController {

    private final VersionService versions;
    private final EditorService editor;
    private final IdempotencyService idempotency;

    VersionController(VersionService versions, EditorService editor, IdempotencyService idempotency) {
        this.versions = versions;
        this.editor = editor;
        this.idempotency = idempotency;
    }

    /** 按时间和 ID 倒序读取历史。before 使用上页 nextCursor，limit 为 1 至 50，参数错误返回 400。 */
    @GetMapping
    VersionPage page(Principal user, @PathVariable UUID projectId, @RequestParam(required = false) String before,
                     @RequestParam(defaultValue = "12") int limit) {
        return versions.page(user.getName(), projectId, before, limit);
    }

    /** 读取指定快照，供预览未加载的任务前版本。作品已删除、版本不存在或无权查看返回 404。 */
    @GetMapping("/{versionId}")
    VersionPage.Item get(Principal user, @PathVariable UUID projectId, @PathVariable UUID versionId) {
        return versions.get(user.getName(), projectId, versionId);
    }

    /** 以指定快照另存为独立作品。原作修订与 baseRevision 不符返回 409，副本标题无效返回 422。 */
    @PostMapping("/{versionId}/copy")
    ResponseEntity<ProjectView> copy(Principal user, @PathVariable UUID projectId, @PathVariable UUID versionId,
                                     @RequestBody CopyVersion request,
                                     @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        String owner = user.getName();
        var selected = versions.get(owner, projectId, versionId);
        var copy = idempotency.execute(owner, "projects/" + projectId + "/versions/" + versionId + "/copy",
                key, request, ProjectView.class,
                () -> editor.copy(owner, projectId, request.baseRevision(), selected, request.title()));
        return ResponseEntity.created(URI.create("/api/v1/projects/" + copy.id())).body(copy);
    }

    /** 将所选快照追加为新版本。修订号与 baseRevision 不符、任务占用或已是当前版本返回 409。 */
    @PostMapping("/{versionId}/restore")
    ProjectView restore(Principal user, @PathVariable UUID projectId, @PathVariable UUID versionId,
                        @RequestBody RestoreVersion request,
                        @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        String owner = user.getName();
        var selected = versions.get(owner, projectId, versionId);
        return idempotency.execute(owner, "projects/" + projectId + "/versions/" + versionId + "/restore",
                key, request, ProjectView.class, () -> editor.restore(owner, projectId, request.baseRevision(), selected));
    }

    record CopyVersion(long baseRevision, String title) { }

    record RestoreVersion(long baseRevision) { }
}
