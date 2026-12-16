package com.yuli.yulight.job;

import com.yuli.yulight.agent.PlanService;
import com.yuli.yulight.agent.PlanStep;
import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.tool.ToolRegistry;
import com.yuli.yulight.usage.ModelUsage;
import com.yuli.yulight.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 管理手动工具、生成任务及 Agent 计划的运行。 */
@Service
public class RunService {

    private final JobStore store;
    private final PlanService plans;
    private final EditorService editor;
    private final ToolRegistry tools;
    private final AssetService assets;
    private final ModelUsage usage;

    RunService(JobStore store, PlanService plans, EditorService editor, ToolRegistry tools,
               AssetService assets, ModelUsage usage) {
        this.store = store;
        this.plans = plans;
        this.editor = editor;
        this.tools = tools;
        this.assets = assets;
        this.usage = usage;
    }

    /** 仅查询当前账号的文生图历史。无效页大小和非本人生成任务的游标均返回 400。 */
    @Transactional(readOnly = true)
    public GenerationPage generations(String owner, int limit, String before) {
        if (limit < 1 || limit > 30) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_LIMIT", "每页记录数应为 1 至 30");
        }
        var items = store.generations(owner, before == null ? null : parseCursor(before), limit + 1);
        if (items.size() <= limit) {
            return new GenerationPage(items, null);
        }
        return new GenerationPage(items.subList(0, limit), items.get(limit - 1).runId());
    }

    private static UUID parseCursor(String before) {
        UUID cursor;
        try {
            cursor = UUID.fromString(before);
        } catch (IllegalArgumentException exception) {
            throw JobStore.invalidCursor();
        }
        if (!cursor.toString().equalsIgnoreCase(before)) {
            throw JobStore.invalidCursor();
        }
        return cursor;
    }

    /** 将文生图请求写入后台队列。 */
    @Transactional
    public RunView generate(String owner, GenerationRequest request) {
        int count = request.count() == null ? 4 : request.count();
        if (request.prompt() == null || request.prompt().isBlank() || request.prompt().length() > 2000
                || count < 1 || count > 4) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_GENERATION", "填写不超过 2000 字的提示词，并选择 1 至 4 张候选图");
        }
        assets.requireRoom(owner);
        UUID id = store.createRun(owner, null, null, null, "GENERATION",
                new GenerationRequest(request.prompt().strip(), count));
        usage.queue(owner, ModelUsage.Kind.GENERATION, count, id);
        return store.event(owner, id);
    }

    /** 仅允许操作本人作品。锁定修订号并校验目标、工具参数和图层数量后才将单步任务入队。 */
    @Transactional
    public RunView executeTool(String owner, UUID projectId, ToolRequest request) {
        var project = editor.lockAtRevision(owner, projectId, request.baseRevision());
        if (request.toolId() == null || request.params() == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_TOOL_REQUEST", "请输入工具和参数");
        }
        tools.validateManualStep(owner, project.document(), request.layerId(), request.toolId(), request.params());
        var step = new PlanStep("manual", request.toolId(), request.layerId(), request.params(), List.of());
        UUID id = store.createRun(owner, projectId, null, request.baseRevision(), "TOOL", step);
        return store.event(owner, id);
    }

    /** 确认不可变的候选计划，并在当前版本排队首个步骤。 */
    @Transactional
    public RunView confirm(String owner, UUID planId) {
        var plan = plans.lock(owner, planId);
        if (plan.runId() != null) {
            return get(owner, plan.runId());
        }
        editor.lockAtRevision(owner, plan.projectId(), plan.baseRevision());
        requirePlanSlot(plan.projectId());
        UUID id = store.createRun(owner, plan.projectId(), planId, plan.baseRevision(), "PLAN", Map.of());
        store.database().update("UPDATE edit_plan SET run_id = ?, status = 'QUEUED' WHERE id = ?", id, planId);
        return store.event(owner, id);
    }

    /** 查询当前账号仍在排队或执行的所有任务快照。 */
    public List<RunView> active(String owner) {
        return store.active(owner);
    }

    /** 查询当前账号的运行快照和最新事件序号。 */
    public RunView get(String owner, UUID runId) {
        return store.view(owner, runId);
    }

    /** 恢复失败步骤，复用同一个运行 ID 和已成功的步骤。 */
    @Transactional
    public RunView retry(String owner, UUID runId) {
        var run = authorizedLock(owner, runId);
        if (RegionRuns.isRegion(run.kind())) {
            throw new ApiException(HttpStatus.CONFLICT, "RUN_NOT_RETRYABLE", "请重新框选并确认后再生成候选");
        }
        if (!run.status().equals("FAILED")) {
            throw new ApiException(HttpStatus.CONFLICT, "RUN_NOT_RETRYABLE", "当前运行状态无法重试");
        }
        if ("GENERATION".equals(run.kind()) && !Boolean.TRUE.equals(store.database().queryForObject("""
                SELECT EXISTS(SELECT 1 FROM job WHERE run_id = ? AND provider_ticket IS NOT NULL)
                """, Boolean.class, runId))) {
            assets.requireRoom(owner);
            usage.queue(owner, ModelUsage.Kind.GENERATION, store.payload(run, GenerationRequest.class).count(), runId);
        }
        if (run.projectId() != null) {
            editor.lockAtRevision(owner, run.projectId(), run.expectedRevision());
        }
        if (run.planId() != null) {
            requirePlanSlot(run.projectId());
            store.database().update("UPDATE plan_step SET status = 'PENDING' WHERE plan_id = ? AND status = 'FAILED'",
                    run.planId());
        }
        store.database().update("""
                UPDATE job SET status = 'QUEUED', lease_token = NULL, lease_until = NULL, available_at = now()
                WHERE run_id = ? AND status = 'FAILED'
                """, runId);
        store.changeStatus(run, "QUEUED", "已重新排队");
        return store.event(owner, runId);
    }

    /** 取消尚未提交的步骤，保留已经创建的画布版本。 */
    @Transactional
    public RunView cancel(String owner, UUID runId) {
        var run = authorizedLock(owner, runId);
        if (List.of("SUCCEEDED", "CANCELLED", "CONFLICTED", "DISCARDED").contains(run.status())) {
            return get(owner, runId);
        }
        if (RegionRuns.CLOUD.equals(run.kind()) && List.of("QUEUED", "RUNNING").contains(run.status())
                && Boolean.TRUE.equals(store.database().queryForObject(
                "SELECT provider_intent FROM job WHERE run_id = ? AND position = 0", Boolean.class, runId))) {
            throw new ApiException(HttpStatus.CONFLICT, "REGION_SUBMITTED", "云端已提交，无法撤回。可在完成后放弃候选");
        }
        store.database().update("UPDATE job SET status = 'CANCELLED' WHERE run_id = ? AND status <> 'SUCCEEDED'", runId);
        if (run.planId() != null) {
            store.database().update("UPDATE plan_step SET status = 'CANCELLED' WHERE plan_id = ? AND status <> 'SUCCEEDED'",
                    run.planId());
        }
        store.changeStatus(run, "CANCELLED", "运行已取消");
        return store.event(owner, runId);
    }

    private JobStore.RunData authorizedLock(String owner, UUID runId) {
        get(owner, runId);
        return store.lockRun(runId);
    }

    private void requirePlanSlot(UUID projectId) {
        Boolean busy = store.database().queryForObject("""
                SELECT EXISTS(SELECT 1 FROM run WHERE project_id = ? AND plan_id IS NOT NULL AND status IN ('QUEUED','RUNNING'))
                """, Boolean.class, projectId);
        if (Boolean.TRUE.equals(busy)) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_ALREADY_RUNNING", "该项目已有一个计划正在运行");
        }
    }

    static ApiException revisionConflict(long current) {
        return new ApiException(HttpStatus.CONFLICT, "REVISION_CONFLICT", "画布版本已更新", Map.of("revision", current));
    }

    /** 文生图提示词及可选的候选图张数。 */
    public record GenerationRequest(String prompt, Integer count) { }

    /** 手动修图的目标图层、工具参数及画布基准修订号。 */
    public record ToolRequest(String toolId, UUID layerId, Map<String, Object> params, long baseRevision) { }
}
