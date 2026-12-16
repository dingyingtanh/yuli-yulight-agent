package com.yuli.yulight.agent;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.editor.Layer;
import com.yuli.yulight.editor.ProjectView;
import com.yuli.yulight.tool.ToolRegistry;
import com.yuli.yulight.usage.ModelUsage;
import com.yuli.yulight.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 保存校验通过的候选计划并限制计划访问范围。 */
@Service
public class PlanService {

    private static final Set<String> ADJUSTABLE_TOOLS = Set.of("crop", "rotate", "adjust");

    private final JdbcTemplate database;
    private final ObjectMapper json;
    private final EditorService editor;
    private final ToolRegistry tools;
    private final Planner planner;
    private final AssetService assets;
    private final ModelUsage usage;

    PlanService(JdbcTemplate database, ObjectMapper json, EditorService editor, ToolRegistry tools, Planner planner,
                AssetService assets, ModelUsage usage) {
        this.database = database;
        this.json = json;
        this.editor = editor;
        this.tools = tools;
        this.planner = planner;
        this.assets = assets;
        this.usage = usage;
    }

    /** 核对作品修订并登记调用额度。在等待供应商期间不占用数据库事务。 */
    public DraftCandidate prepareDraft(String owner, UUID projectId, long baseRevision, String instruction, UUID layerId, String key) {
        if (instruction == null || instruction.isBlank() || instruction.length() > 2000) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_INSTRUCTION", "请输入 1 至 2000 个字符的编辑指令");
        }
        var project = projectAtRevision(owner, projectId, baseRevision);
        var layers = project.document().layers();
        Layer selected = layers.reversed().stream().filter(layer -> layerId == null ? layer.visible() : layer.id().equals(layerId))
                .findFirst().orElseThrow(() -> invalidPlan("请选择一个需要编辑的图层"));
        if (selected.locked()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "LAYER_LOCKED", "图层已锁定，请先手动解锁");
        }
        var target = assets.get(owner, selected.assetId());
        UUID attempt = usage.beginPlan(owner, projectId, key, planner.modelName());
        List<PlanStep> steps;
        try {
            steps = planner.plan(instruction.strip(), project,
                    new Planner.Target(selected.id(), target.width(), target.height()),
                    (input, output) -> usage.finishPlan(attempt, input, output));
        } catch (IllegalArgumentException exception) {
            throw invalidPlan(exception.getMessage());
        }
        return new DraftCandidate(projectId, baseRevision, steps);
    }

    /** 校验并保存已生成的候选。只写入本人作品在指定修订下的计划，修订变化时返回 409。 */
    @Transactional
    public PlanView saveDraft(String owner, DraftCandidate draft) {
        var project = editor.lockAtRevision(owner, draft.projectId(), draft.baseRevision());
        return validateAndSave(owner, project, targets(owner, project), draft.steps());
    }

    /** 供应商返回的草案只在服务端传递，保存前须检查作品及步骤。 */
    public record DraftCandidate(UUID projectId, long baseRevision, List<PlanStep> steps) { }

    /**
     * 仅允许本人对待确认计划的裁剪、旋转和调色步骤替换参数。请求须携带原修订号和变更列表。
     * 只保存新草案，不调用规划模型或写入素材。原计划已确认或作品修订过期时返回 409。
     */
    @Transactional
    public PlanView revise(String owner, UUID planId, JsonNode request) {
        var source = lock(owner, planId);
        if (!"AWAITING_CONFIRMATION".equals(source.status()) || source.runId() != null) {
            throw new ApiException(HttpStatus.CONFLICT, "PLAN_ALREADY_CONFIRMED", "计划已确认，不能继续调整");
        }
        var revision = request.path("baseRevision");
        var changes = request.path("changes");
        if (request.size() != 2 || !revision.isIntegralNumber() || !revision.canConvertToLong()
                || !changes.isArray() || changes.isEmpty() || changes.size() > source.steps().size()) {
            throw invalidPlan("请提供原修订号和需要调整的步骤");
        }
        var project = projectAtRevision(owner, source.projectId(), source.baseRevision());
        if (revision.longValue() != source.baseRevision()) {
            throw new ApiException(HttpStatus.CONFLICT, "REVISION_CONFLICT", "修订号与原计划不一致",
                    Map.of("revision", project.revision()));
        }
        var steps = replaceParameters(source.steps(), changes);
        return validateAndSave(owner, project, targets(owner, project), steps);
    }

    private List<PlanStep> replaceParameters(List<PlanStep> original, JsonNode changes) {
        // 严格检查字段，避免客户端提交的工具、图层或依赖被反序列化时静默忽略。
        Map<String, JsonNode> replacements = new HashMap<>();
        for (JsonNode change : changes) {
            var id = change.path("stepId");
            var params = change.path("params");
            if (change.size() != 2 || !id.isString() || id.asString().isBlank() || !params.isObject()) {
                throw invalidPlan("每项调整只能包含步骤 ID 和完整参数");
            }
            if (replacements.putIfAbsent(id.asString(), params) != null) {
                throw invalidPlan("同一步骤不能重复调整");
            }
        }
        var steps = new ArrayList<>(original);
        for (int i = 0; i < original.size(); i++) {
            var step = original.get(i);
            var params = replacements.remove(step.id());
            if (params == null) continue;
            if (!ADJUSTABLE_TOOLS.contains(step.toolId())) {
                throw invalidPlan("第 " + (i + 1) + " 步不支持调整，只能修改裁剪、旋转和调色参数");
            }
            steps.set(i, new PlanStep(step.id(), step.toolId(), step.layerId(),
                    json.treeToValue(params, new TypeReference<Map<String, Object>>() { }), step.dependsOn()));
        }
        if (!replacements.isEmpty()) {
            throw invalidPlan("调整引用了原计划中不存在的步骤");
        }
        return steps;
    }

    private ProjectView projectAtRevision(String owner, UUID projectId, long baseRevision) {
        var project = editor.get(owner, projectId);
        if (project.revision() != baseRevision) {
            throw new ApiException(HttpStatus.CONFLICT, "REVISION_CONFLICT", "画布版本已更新", Map.of("revision", project.revision()));
        }
        return project;
    }

    private Map<UUID, ToolRegistry.PlanLayer> targets(String owner, ProjectView project) {
        Map<UUID, ToolRegistry.PlanLayer> targets = new HashMap<>();
        for (Layer layer : project.document().layers()) {
            var asset = assets.get(owner, layer.assetId());
            targets.put(layer.id(), new ToolRegistry.PlanLayer(layer, asset.width(), asset.height()));
        }
        return targets;
    }

    private PlanView validateAndSave(String owner, ProjectView project, Map<UUID, ToolRegistry.PlanLayer> targets,
                                     List<PlanStep> proposed) {
        List<PlanStep> steps;
        try {
            steps = PlanValidator.order(proposed);
        } catch (IllegalArgumentException exception) {
            throw invalidPlan(exception.getMessage());
        }
        int layerCount = targets.size();
        for (int i = 0; i < steps.size(); i++) {
            var step = steps.get(i);
            try {
                var target = targets.get(step.layerId());
                if (target == null) {
                    throw invalidPlan("计划引用了不存在或已移除的图层");
                }
                // 副本的 ID 在执行时才生成，只影响图层数量，不能被同一份计划的后续步骤引用。
                tools.requirePlanTool(step.toolId());
                layerCount = tools.validateStep(project.document(), step.layerId(), step.toolId(), step.params(), layerCount);
                if (step.toolId().equals("remove")) {
                    targets.remove(step.layerId());
                } else {
                    targets.put(step.layerId(), target.after(step.toolId(), step.params()));
                }
            } catch (ApiException error) {
                throw new ApiException(error.status(), error.code(), "第 " + (i + 1) + " 步，" + error.getMessage(),
                        Map.of("stepId", step.id(), "stepNumber", i + 1));
            }
        }
        // 模型返回时作品可能已被修改或删除，仅在保存前锁定并复核，避免规划期间阻塞其他窗口。
        UUID projectId = project.id();
        long baseRevision = project.revision();
        editor.lockAtRevision(owner, projectId, baseRevision);
        UUID id = UUID.randomUUID();
        database.update("INSERT INTO edit_plan(id, owner_id, project_id, base_revision) VALUES (?, ?, ?, ?)",
                id, owner, projectId, baseRevision);
        for (int position = 0; position < steps.size(); position++) {
            database.update("INSERT INTO plan_step(plan_id, position, specification) VALUES (?, ?, CAST(? AS jsonb))",
                    id, position, json.writeValueAsString(steps.get(position)));
        }
        return new PlanView(id, projectId, baseRevision, "AWAITING_CONFIRMATION", steps, null);
    }

    private ApiException invalidPlan(String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PLAN", message);
    }

    /** 读取当前账号的计划。 */
    public PlanView get(String owner, UUID planId) {
        return load(owner, planId, false);
    }

    /** 在操作事务中锁定待确认计划，串行化重复确认。 */
    public PlanView lock(String owner, UUID planId) {
        return load(owner, planId, true);
    }

    private PlanView load(String owner, UUID planId, boolean lock) {
        var header = database.query("""
                        SELECT project_id, base_revision, status, run_id FROM edit_plan WHERE id = ? AND owner_id = ?
                        """ + (lock ? " FOR UPDATE" : ""),
                (result, row) -> new PlanView(planId, result.getObject(1, UUID.class), result.getLong(2),
                        result.getString(3), List.of(), result.getObject(4, UUID.class)), planId, owner)
                .stream().findFirst().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PLAN_NOT_FOUND", "计划不存在"));
        var steps = database.query("SELECT specification::text FROM plan_step WHERE plan_id = ? ORDER BY position",
                (result, row) -> json.readValue(result.getString(1), PlanStep.class), planId);
        return new PlanView(planId, header.projectId(), header.baseRevision(), header.status(), steps, header.runId());
    }

    /** 已冻结的计划描述及其执行状态。 */
    public record PlanView(UUID id, UUID projectId, long baseRevision, String status, List<PlanStep> steps, UUID runId) { }
}
