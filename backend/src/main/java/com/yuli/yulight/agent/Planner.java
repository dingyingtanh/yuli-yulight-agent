package com.yuli.yulight.agent;

import com.yuli.yulight.editor.ProjectView;

import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;

/** 从已授权的项目摘要生成候选修图计划。 */
public interface Planner {

    /** 根据用户指令返回待服务端校验的工具步骤。 */
    List<PlanStep> plan(String instruction, ProjectView project, Target target);

    /** 返回规划模型的公开标识，未知时为 null。 */
    default String modelName() {
        return null;
    }

    /** 通过回调传递输入和输出 token。没有供应商用量时可用 null，回调不包含用户输入或模型文本。 */
    default List<PlanStep> plan(String instruction, ProjectView project, Target target, BiConsumer<Integer, Integer> usage) {
        List<PlanStep> steps = plan(instruction, project, target);
        usage.accept(null, null);
        return steps;
    }

    /** 用户选中的图层及其原始素材像素尺寸。 */
    record Target(UUID layerId, int width, int height) { }
}
