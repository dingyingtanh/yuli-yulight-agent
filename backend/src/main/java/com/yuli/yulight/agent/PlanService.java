package com.yuli.yulight.agent;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.EditorService;
import com.yuli.yulight.editor.Layer;
import com.yuli.yulight.tool.ToolRegistry;
import com.yuli.yulight.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 保存校验通过的候选计划并限制计划访问范围。 */
@Service
public class PlanService {

    private final JdbcTemplate database;
    private final ObjectMapper json;
    private final EditorService editor;
    private final ToolRegistry tools;
    private final Planner planner;
    private final AssetService assets;

    PlanService(JdbcTemplate database, ObjectMapper json, EditorService editor, ToolRegistry tools, Planner planner,
                AssetService assets) {
        this.database = database;
        this.json = json;
        this.editor = editor;
        this.tools = tools;
        this.planner = planner;
        this.assets = assets;
    }

    /** 生成候选计划并保存已验证的工具和依赖，等待用户确认。 */
    @Transactional
    public PlanView draft(String owner, UUID projectId, long baseRevision, String instruction, UUID layerId) {
        if (instruction == null || instruction.isBlank() || instruction.length() > 2000) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_INSTRUCTION", "请输入 1 至 2000 个字符的编辑指令");
        }
        var project = editor.get(owner, projectId);
        if (project.revision() != baseRevision) {
            throw new ApiException(HttpStatus.CONFLICT, "REVISION_CONFLICT", "画布版本已更新", Map.of("revision", project.revision()));
        }
        var layers = project.document().layers();
        Layer selected = layers.reversed().stream().filter(layer -> layerId == null ? layer.visible() : layer.id().equals(layerId))
                .findFirst().orElseThrow(() -> invalidPlan("请选择一个需要编辑的图层"));
        Map<UUID, Planner.Target> targets = new HashMap<>();
        for (Layer layer : layers) {
            var asset = assets.get(owner, layer.assetId());
            targets.put(layer.id(), new Planner.Target(layer.id(), asset.width(), asset.height()));
        }
        List<PlanStep> steps;
        try {
            steps = PlanValidator.order(planner.plan(instruction.strip(), project, targets.get(selected.id())));
        } catch (IllegalArgumentException exception) {
            throw invalidPlan(exception.getMessage());
        }
        for (PlanStep step : steps) {
            Planner.Target target = targets.get(step.layerId());
            if (target == null) {
                throw invalidPlan("计划引用了不存在的图层");
            }
            tools.validate(step.toolId(), step.params());
            if (step.toolId().equals("crop")) {
                targets.put(step.layerId(), cropTarget(step, target));
            }
        }
        // 模型返回时作品可能已被修改或删除，仅在保存前锁定并复核，避免规划期间阻塞其他窗口。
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

    private Planner.Target cropTarget(PlanStep step, Planner.Target target) {
        int x = ((Number) step.params().get("x")).intValue();
        int y = ((Number) step.params().get("y")).intValue();
        int width = ((Number) step.params().get("width")).intValue();
        int height = ((Number) step.params().get("height")).intValue();
        if (x + width > target.width() || y + height > target.height()) {
            throw invalidPlan("裁剪区域超出目标图层的素材范围");
        }
        return new Planner.Target(target.layerId(), width, height);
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
