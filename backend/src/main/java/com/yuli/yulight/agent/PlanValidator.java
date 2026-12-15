package com.yuli.yulight.agent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class PlanValidator {

    private PlanValidator() { }

    static List<PlanStep> order(List<PlanStep> steps) {
        if (steps == null || steps.isEmpty() || steps.size() > 8) {
            throw new IllegalArgumentException("当前指令需要 1 至 8 个可执行的编辑步骤");
        }
        Map<String, PlanStep> pending = new LinkedHashMap<>();
        for (PlanStep step : steps) {
            if (step == null || step.id() == null || !step.id().matches("[A-Za-z0-9_-]{1,32}")
                    || step.toolId() == null || step.layerId() == null || step.params() == null
                    || step.dependsOn() == null || pending.putIfAbsent(step.id(), step) != null) {
                throw new IllegalArgumentException("计划步骤格式不正确或存在重复 ID");
            }
        }
        for (PlanStep step : steps) {
            if (!pending.keySet().containsAll(step.dependsOn())) {
                throw new IllegalArgumentException("计划引用了不存在的依赖步骤");
            }
        }
        List<PlanStep> ordered = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        Map<String, Set<String>> ancestry = new HashMap<>();
        Map<UUID, String> lastLayerEdit = new HashMap<>();
        while (!pending.isEmpty()) {
            PlanStep step = pending.values().stream().filter(candidate -> visited.containsAll(candidate.dependsOn()))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("编辑计划含循环依赖"));
            Set<String> dependencies = new HashSet<>(step.dependsOn());
            step.dependsOn().forEach(id -> dependencies.addAll(ancestry.get(id)));
            String previous = lastLayerEdit.put(step.layerId(), step.id());
            if (previous != null && !dependencies.contains(previous)) {
                throw new IllegalArgumentException("编辑同一图层的步骤需要声明依赖关系");
            }
            ancestry.put(step.id(), dependencies);
            ordered.add(step);
            pending.remove(step.id());
            visited.add(step.id());
        }
        return List.copyOf(ordered);
    }
}
