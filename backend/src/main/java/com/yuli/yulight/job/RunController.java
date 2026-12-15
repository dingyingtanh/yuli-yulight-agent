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

import java.net.URI;
import java.security.Principal;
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
        var plan = idempotency.execute(owner, "draft-" + projectId, key, request, PlanService.PlanView.class,
                () -> plans.draft(owner, projectId, request.baseRevision(), request.instruction(), request.layerId()));
        return ResponseEntity.created(URI.create("/api/v1/plans/" + plan.id())).body(plan);
    }

    /** 返回已保存的计划以及运行 ID。 */
    @GetMapping("/plans/{planId}")
    public PlanService.PlanView plan(Principal user, @PathVariable UUID planId) {
        return plans.get(user.getName(), planId);
    }

    /** 确认计划并排队，重复确认返回同一个运行。 */
    @PostMapping("/plans/{planId}/confirmations")
    public ResponseEntity<RunView> confirm(Principal user, @PathVariable UUID planId,
                                           @RequestHeader(value = KEY, required = false) String key) {
        String owner = user.getName();
        return accepted(idempotency.execute(owner, "confirm-" + planId, key, planId, RunView.class,
                () -> runs.confirm(owner, planId)));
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
