package com.yuli.yulight.job;

import com.yuli.yulight.agent.PlanService;
import com.yuli.yulight.web.IdempotencyService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.security.Principal;
import java.util.List;
import java.util.UUID;

/** 提供文生图、编辑计划、后台运行和事件订阅接口。 */
@RestController
@RequestMapping("/api/v1")
public class RunController {

    private static final String KEY = "Idempotency-Key";

    private final RunService runs;
    private final PlanService plans;
    private final RunEvents events;
    private final IdempotencyService idempotency;

    RunController(RunService runs, PlanService plans, RunEvents events, IdempotencyService idempotency) {
        this.runs = runs;
        this.plans = plans;
        this.events = events;
        this.idempotency = idempotency;
    }

    /**
     * 按创建时间倒序查询当前登录账号的文生图记录。limit 默认为 8，范围为 1 至 30。
     * 首次查询省略 before，后续传入上一页的 nextCursor。无效页大小或不可用游标返回 400。
     */
    @GetMapping("/generations")
    public GenerationPage generations(Principal user, @RequestParam(defaultValue = "8") int limit,
                                      @RequestParam(required = false) String before) {
        return runs.generations(user.getName(), limit, before);
    }

    /** 提交文生图任务并返回运行地址。 */
    @PostMapping("/generations")
    public ResponseEntity<RunView> generate(Principal user, @RequestBody RunService.GenerationRequest request,
                                            @RequestHeader(value = KEY, required = false) String key) {
        String owner = user.getName();
        return accepted(idempotency.execute(owner, "generations", key, request, RunView.class,
                () -> runs.generate(owner, request)));
    }

    /** 提交针对当前画布版本的单步工具操作。 */
    @PostMapping("/projects/{projectId}/tool-runs")
    public ResponseEntity<RunView> tool(Principal user, @PathVariable UUID projectId, @RequestBody RunService.ToolRequest request,
                                        @RequestHeader(value = KEY, required = false) String key) {
        String owner = user.getName();
        return accepted(idempotency.execute(owner, "tool-" + projectId, key, request, RunView.class,
                () -> runs.executeTool(owner, projectId, request)));
    }

    /** 生成待确认计划。此操作只保存候选步骤。 */
    @PostMapping("/projects/{projectId}/plans")
    public ResponseEntity<PlanService.PlanView> draft(Principal user, @PathVariable UUID projectId, @RequestBody PlanRequest request,
                                                    @RequestHeader(value = KEY, required = false) String key) {
        String owner = user.getName();
        String scope = "draft-" + projectId;
        var plan = idempotency.completed(owner, scope, key, request, PlanService.PlanView.class).orElseGet(() -> {
            var draft = plans.prepareDraft(owner, projectId, request.baseRevision(), request.instruction(), request.layerId(), key);
            return idempotency.execute(owner, scope, key, request, PlanService.PlanView.class,
                    () -> plans.saveDraft(owner, draft));
        });
        return ResponseEntity.created(URI.create("/api/v1/plans/" + plan.id())).body(plan);
    }

    /** 返回已保存的计划以及运行 ID。 */
    @GetMapping("/plans/{planId}")
    public PlanService.PlanView plan(Principal user, @PathVariable UUID planId) {
        return plans.get(user.getName(), planId);
    }

    /**
     * 调整本人待确认计划，返回新草案。请求包含 baseRevision 和 changes，后者每项只接受 stepId 和完整 params。
     * 原计划、目标图层及依赖不变。无权访问返回 404，修订或状态冲突返回 409，参数或步骤无效返回 422。
     */
    @PostMapping("/plans/{planId}/drafts")
    public ResponseEntity<PlanService.PlanView> revise(Principal user, @PathVariable UUID planId,
                                                      @RequestBody JsonNode request,
                                                      @RequestHeader(value = KEY, required = false) String key) {
        String owner = user.getName();
        var draft = idempotency.execute(owner, "revise-" + planId, key, request, PlanService.PlanView.class,
                () -> plans.revise(owner, planId, request));
        return ResponseEntity.created(URI.create("/api/v1/plans/" + draft.id())).body(draft);
    }

    /** 确认计划并排队，重复确认返回同一个运行。 */
    @PostMapping("/plans/{planId}/confirmations")
    public ResponseEntity<RunView> confirm(Principal user, @PathVariable UUID planId,
                                           @RequestHeader(value = KEY, required = false) String key) {
        String owner = user.getName();
        return accepted(idempotency.execute(owner, "confirm-" + planId, key, planId, RunView.class,
                () -> runs.confirm(owner, planId)));
    }

    /** 按创建时间倒序返回当前登录账号排队中和执行中的生图及编辑任务，供刷新页面后恢复订阅。 */
    @GetMapping("/runs/active")
    public List<RunView> active(Principal user) {
        return runs.active(user.getName());
    }

    /** 从持久化运行数据读取当前快照。 */
    @GetMapping("/runs/{runId}")
    public RunView run(Principal user, @PathVariable UUID runId) {
        return runs.get(user.getName(), runId);
    }

    /** 回放事件并订阅后续进度，浏览器自动重连时优先读取事件头。 */
    @GetMapping(value = "/runs/{runId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> events(Principal user, @PathVariable UUID runId,
                                            @RequestParam(defaultValue = "0") long after,
                                            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        return ResponseEntity.ok().header("Cache-Control", "no-cache, no-store").header("X-Accel-Buffering", "no")
                .body(events.subscribe(user.getName(), runId, after, lastEventId));
    }

    /** 重试当前运行中失败的工作项。 */
    @PostMapping("/runs/{runId}/retries")
    public RunView retry(Principal user, @PathVariable UUID runId,
                         @RequestHeader(value = KEY, required = false) String key) {
        String owner = user.getName();
        return idempotency.execute(owner, "retry-" + runId, key, runId, RunView.class, () -> runs.retry(owner, runId));
    }

    /** 取消当前运行中还未保存的工作项。 */
    @PostMapping("/runs/{runId}/cancellations")
    public RunView cancel(Principal user, @PathVariable UUID runId,
                          @RequestHeader(value = KEY, required = false) String key) {
        String owner = user.getName();
        return idempotency.execute(owner, "cancel-" + runId, key, runId, RunView.class, () -> runs.cancel(owner, runId));
    }

    private ResponseEntity<RunView> accepted(RunView run) {
        return ResponseEntity.accepted().location(URI.create("/api/v1/runs/" + run.runId())).body(run);
    }

    /** 候选计划的用户指令和画布基准修订号。 */
    public record PlanRequest(String instruction, long baseRevision, UUID layerId) { }
}
