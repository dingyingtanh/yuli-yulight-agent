package com.yuli.yulight.agent;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PlanValidatorTest {

    private final UUID layer = UUID.randomUUID();

    @Test
    void schedulesDependenciesBeforeTheStepThatUsesThem() {
        var crop = step("crop", List.of());
        var adjust = step("adjust", List.of("crop"));

        assertThat(PlanValidator.order(List.of(adjust, crop))).containsExactly(crop, adjust);
    }

    @Test
    void rejectsCyclesBeforeExecution() {
        assertThatThrownBy(() -> PlanValidator.order(List.of(
                step("crop", List.of("adjust")), step("adjust", List.of("crop")))))
                .hasMessageContaining("循环");
    }

    @Test
    void rejectsMissingDependencies() {
        assertThatThrownBy(() -> PlanValidator.order(List.of(step("adjust", List.of("missing")))))
                .hasMessageContaining("依赖");
    }

    @Test
    void rejectsAnImplicitOrderForTwoEditsOfOneLayer() {
        assertThatThrownBy(() -> PlanValidator.order(List.of(step("crop", List.of()), step("adjust", List.of()))))
                .hasMessageContaining("同一图层");
    }

    private PlanStep step(String id, List<String> dependencies) {
        return new PlanStep(id, id, layer, Map.of(), dependencies);
    }
}
