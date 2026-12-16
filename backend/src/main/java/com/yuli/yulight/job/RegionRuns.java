package com.yuli.yulight.job;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.editor.ProjectView;
import com.yuli.yulight.editor.RegionEdit;
import com.yuli.yulight.editor.RegionProcessor;
import com.yuli.yulight.provider.ImageProvider;
import com.yuli.yulight.provider.WanRegionRequest;
import com.yuli.yulight.usage.ModelUsage;
import com.yuli.yulight.web.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/** 框选生成和采纳分离。选框、原修订和结果均从本账号的任务读取，不接受客户端指定候选素材。 */
@Service
class RegionRuns {
    static final String LOCAL = "REGION_LOCAL";
    static final String CLOUD = "REGION_CLOUD";
    private static final int DAILY_LIMIT = 5;
    private final JobStore store;
    private final EditorService editor;
    private final AssetService assets;
    private final RegionProcessor processor;
    private final ImageProvider images;
    private final ModelUsage usage;
    private final boolean enabled;
    private final boolean jobsEnabled;

    RegionRuns(JobStore store, EditorService editor, AssetService assets, RegionProcessor processor, ImageProvider images,
               ModelUsage usage,
               @Value("${yulight.region.cloud-enabled:false}") boolean enabled,
               @Value("${yulight.jobs.enabled:true}") boolean jobsEnabled) {
        this.store = store;
        this.editor = editor;
        this.assets = assets;
        this.processor = processor;
        this.images = images;
        this.usage = usage;
        this.enabled = enabled;
        this.jobsEnabled = jobsEnabled;
    }

    static boolean isRegion(String kind) {
        return LOCAL.equals(kind) || CLOUD.equals(kind);
    }

    boolean cloudEnabled() {
        return enabled && jobsEnabled && images.supportsRegion();
    }

    void requireCloud(RegionEdit request) {
        if (!cloudEnabled() || !request.cloud() || !request.confirmed()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "REGION_DISABLED", "云端重绘未启用或尚未确认整图传输与费用");
        }
    }

    // 按北京时间的入队日计数。失败、取消、结果未知均不退还名额，查询票据和同键回放不新增。
    private int remaining(String owner) {
        int used = store.database().queryForObject("""
                SELECT count(*) FROM run WHERE owner_id = ? AND kind = 'REGION_CLOUD'
                    AND created_at >= date_trunc('day', now(), 'Asia/Shanghai')
                """, Integer.class, owner);
        return Math.max(0, DAILY_LIMIT - used);
    }

    private boolean inFlight(String owner) {
        return Boolean.TRUE.equals(store.database().queryForObject("""
                SELECT EXISTS(SELECT 1 FROM run WHERE owner_id = ? AND kind = 'REGION_CLOUD'
                              AND status IN ('QUEUED', 'RUNNING'))
                """, Boolean.class, owner));
    }

    private void requireSlot(String owner) {
        // 项目锁不能序列化同一账号在不同作品上的提交，事务锁一直持有到任务真正入库。
        store.database().query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                (row, i) -> true, "region:" + owner);
        if (inFlight(owner)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "REGION_BUSY", "账号已有云端框选任务，请等待完成");
        }
        if (remaining(owner) == 0) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "REGION_LIMIT", "今日 5 次云端框选额度已用完");
        }
    }

    @Transactional(readOnly = true)
    Options options(String owner, UUID projectId, UUID layerId, long revision) {
        var project = editor.get(owner, projectId);
        if (revision != project.revision()) throw RunService.revisionConflict(project.revision());
        var layer = project.document().layers().stream().filter(value -> value.id().equals(layerId)).findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "LAYER_NOT_FOUND", "图层不存在"));
        var asset = assets.get(owner, layer.assetId());
        var latest = store.database().query("""
                SELECT id, payload::text FROM run WHERE owner_id = ? AND project_id = ? AND expected_revision = ?
                  AND kind IN ('REGION_LOCAL','REGION_CLOUD') AND payload ->> 'layerId' = ?
                ORDER BY created_at DESC, id DESC LIMIT 1
                """, (row, i) -> new Candidate(store.view(owner, row.getObject(1, UUID.class)),
                        store.json().readValue(row.getString(2), RegionEdit.class)),
                owner, projectId, revision, layerId.toString()).stream()
                .filter(item -> !List.of("DISCARDED", "CANCELLED").contains(item.run().status())).findFirst().orElse(null);
        boolean cloud = cloudEnabled();
        return new Options(cloud, cloud ? remaining(owner) : 0, cloud && inFlight(owner),
                WanRegionRequest.supportsSize(asset.width(), asset.height()), asset.width(), asset.height(), latest);
    }

    @Transactional
    RunView create(String owner, UUID projectId, RegionEdit request, String key) {
        var project = editor.lockAtRevision(owner, projectId, request.baseRevision());
        if (request.cloud()) {
            requireCloud(request);
            if (key == null || key.isBlank()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "MISSING_IDEMPOTENCY_KEY", "云端重绘需要唯一提交标识");
            }
        }
        if (!jobsEnabled) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "JOBS_DISABLED", "后台任务未开启");
        }
        processor.validate(owner, project, request);
        if (request.cloud()) {
            assets.requireRoom(owner);
            requireSlot(owner);
        }
        if (Boolean.TRUE.equals(store.database().queryForObject("""
                SELECT EXISTS(SELECT 1 FROM run WHERE project_id = ? AND kind IN ('REGION_LOCAL','REGION_CLOUD')
                        AND status IN ('QUEUED','RUNNING'))
                """, Boolean.class, projectId))) {
            throw new ApiException(HttpStatus.CONFLICT, "REGION_PENDING", "该作品已有框选任务，请等待完成");
        }
        UUID id = store.createRun(owner, projectId, null, request.baseRevision(), request.cloud() ? CLOUD : LOCAL, request);
        if (request.cloud()) usage.queue(owner, ModelUsage.Kind.REGION_CLOUD, 1, id);
        return store.event(owner, id);
    }

    private JobStore.RunData candidate(String owner, UUID projectId, UUID runId) {
        var view = store.view(owner, runId);
        if (!projectId.equals(view.projectId()) || !isRegion(view.kind())) throw JobStore.notFound();
        return store.lockRun(runId);
    }

    @Transactional
    ProjectView apply(String owner, UUID projectId, UUID runId, long revision) {
        var run = candidate(owner, projectId, runId);
        if (run.expectedRevision() != revision) throw RunService.revisionConflict(editor.get(owner, projectId).revision());
        if (!run.status().equals("SUCCEEDED")) {
            throw new ApiException(HttpStatus.CONFLICT, "CANDIDATE_UNAVAILABLE", "候选尚未生成或已被放弃");
        }
        var request = store.payload(run, RegionEdit.class);
        var id = store.view(owner, runId).assetIds().getFirst();
        return editor.applyRegion(owner, projectId, runId, request, id);
    }

    @Transactional
    RunView discard(String owner, UUID projectId, UUID runId) {
        var run = candidate(owner, projectId, runId);
        if ("DISCARDED".equals(run.status())) return store.view(owner, runId);
        if (!"SUCCEEDED".equals(run.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CANDIDATE_UNAVAILABLE", "当前没有可以放弃的候选");
        }
        editor.lockAtRevision(owner, projectId, run.expectedRevision());
        store.changeStatus(run, "DISCARDED", "已放弃候选，原画布未改动");
        return store.event(owner, runId);
    }

    record Options(boolean cloudEnabled, int remaining, boolean cloudBusy, boolean sizeSupported,
                   int width, int height, Candidate latest) { }
    record Candidate(RunView run, RegionEdit request) { }
}
