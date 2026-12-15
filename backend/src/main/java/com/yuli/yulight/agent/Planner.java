package com.yuli.yulight.agent;

import com.yuli.yulight.editor.ProjectView;

import java.util.List;
import java.util.UUID;

/** 从已授权的项目摘要生成候选修图计划。 */
public interface Planner {

    /** 根据用户指令返回待服务端校验的工具步骤。 */
    List<PlanStep> plan(String instruction, ProjectView project, Target target);

    /** 用户选中的图层及其原始素材像素尺寸。 */
    record Target(UUID layerId, int width, int height) { }
}
