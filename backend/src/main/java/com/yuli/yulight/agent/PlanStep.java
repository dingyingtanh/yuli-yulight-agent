package com.yuli.yulight.agent;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 计划步骤及其目标图层、工具参数和前置步骤。 */
public record PlanStep(String id, String toolId, UUID layerId, Map<String, Object> params, List<String> dependsOn) { }
