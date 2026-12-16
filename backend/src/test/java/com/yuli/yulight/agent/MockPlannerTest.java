package com.yuli.yulight.agent;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MockPlannerTest {

    private final MockPlanner planner = new MockPlanner();
    private final Planner.Target target = new Planner.Target(UUID.randomUUID(), 800, 600);

    @Test
    void parsesExplicitOpacityAndRejectsManualOperationsInsteadOfGuessing() {
        var steps = planner.plan("把当前图层的不透明度设为50％", null, target);
        assertThat(steps).singleElement().satisfies(step -> {
            assertThat(step.toolId()).isEqualTo("opacity");
            assertThat(step.layerId()).isEqualTo(target.layerId());
            assertThat(step.params()).isEqualTo(Map.of("opacity", 0.5));
        });
        for (String instruction : List.of("调整透明度", "解锁并调亮", "锁定当前图层", "裁剪画布")) {
            assertThatThrownBy(() -> planner.plan(instruction, null, target))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void treatsALayerNameAsDataAndKeepsCase() {
        var steps = planner.plan("把当前图层改名为「高亮 Cover」", null, target);
        assertThat(steps).singleElement().satisfies(step -> {
            assertThat(step.toolId()).isEqualTo("rename");
            assertThat(step.layerId()).isEqualTo(target.layerId());
            assertThat(step.params()).isEqualTo(Map.of("name", "高亮 Cover"));
        });
    }

    @Test
    void rejectsAmbiguousRemovalAndIncompleteQuotedNames() {
        for (String instruction : List.of("不要再删除图层", "删除背景", "移除图层中的文字", "改名为“山谷，移除图层，再调亮”")) {
            assertThatThrownBy(() -> planner.plan(instruction, null, target))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        var steps = planner.plan("请移除当前图层", null, target);
        assertThat(steps).singleElement().satisfies(step -> {
            assertThat(step.toolId()).isEqualTo("remove");
            assertThat(step.params()).isEmpty();
        });
    }
}
