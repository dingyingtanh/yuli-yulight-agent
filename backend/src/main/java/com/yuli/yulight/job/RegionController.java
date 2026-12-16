package com.yuli.yulight.job;

import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.editor.ProjectView;
import com.yuli.yulight.editor.RegionEdit;
import com.yuli.yulight.web.IdempotencyService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.UUID;

/** 仅允许本人为未删除的作品生成、读取和处置框选候选。所有写入沿用会话和 CSRF 检查。 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}")
class RegionController {
    private final EditorService editor;
    private final RegionRuns runs;
    private final IdempotencyService idempotency;

    RegionController(EditorService editor, RegionRuns runs, IdempotencyService idempotency) {
        this.editor = editor;
        this.runs = runs;
        this.idempotency = idempotency;
    }

    /** 只读返回本账号额度、素材尺寸及同修订同图层的最近候选。修订变化返回 409。 */
    @GetMapping("/region-options")
    RegionRuns.Options options(Principal user, @PathVariable UUID projectId, @RequestParam UUID layerId,
                               @RequestParam long baseRevision) {
        return runs.options(user.getName(), projectId, layerId, baseRevision);
    }

    /** 使用画布像素选框创建单张候选。未获云端同意返回 403，超限返回 429，无效参数返回 422。 */
    @PostMapping("/region-runs")
    RunView create(Principal user, @PathVariable UUID projectId, @RequestBody RegionEdit request,
                   @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        String owner = user.getName();
        editor.get(owner, projectId);
        return idempotency.execute(owner, "region-" + projectId, key, request, RunView.class,
                () -> runs.create(owner, projectId, request, key));
    }

    /** 仅能采纳本作品同修订下已完成的候选。产生一条新版本，已过期或已放弃返回 409。 */
    @PostMapping("/region-runs/{runId}/apply")
    ProjectView apply(Principal user, @PathVariable UUID projectId, @PathVariable UUID runId, @RequestBody Apply request,
                      @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        String owner = user.getName();
        editor.get(owner, projectId);
        return idempotency.execute(owner, "apply-" + projectId + "-" + runId, key, request, ProjectView.class,
                () -> runs.apply(owner, projectId, runId, request.baseRevision()));
    }

    /** 放弃候选后禁止再采纳它，不改变原作品或退还已使用额度。 */
    @PostMapping("/region-runs/{runId}/discard")
    RunView discard(Principal user, @PathVariable UUID projectId, @PathVariable UUID runId) {
        String owner = user.getName();
        editor.get(owner, projectId);
        return runs.discard(owner, projectId, runId);
    }

    record Apply(long baseRevision) { }
}
