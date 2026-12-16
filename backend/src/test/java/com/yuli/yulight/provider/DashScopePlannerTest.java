package com.yuli.yulight.provider;

import com.yuli.yulight.editor.CanvasDocument;
import com.yuli.yulight.editor.Layer;
import com.yuli.yulight.editor.ProjectView;
import com.yuli.yulight.agent.Planner;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DashScopePlannerTest {

    private static final UUID LAYER_ID = UUID.fromString("ffb60997-de7c-49bb-be7c-6e3d3a8a7e9a");

    @Test
    void parsesProviderJsonIntoTheCheckedPlanContract() {
        var planner = new DashScopePlanner(JsonMapper.builder().build(), List::of, request -> response("""
                {"steps":[{"id":"a","toolId":"adjust","layerId":"%s","params":{"brightness":12},"dependsOn":[]}]}
                """.formatted(LAYER_ID)));

        var steps = planner.plan("提高亮度", project(), new Planner.Target(LAYER_ID, 24, 32));

        assertThat(steps).hasSize(1);
        assertThat(steps.getFirst().layerId()).isEqualTo(LAYER_ID);
        assertThat(steps.getFirst().params()).containsExactlyEntriesOf(Map.of("brightness", 12));
    }

    @Test
    void rejectsUnstructuredProviderOutput() {
        var planner = new DashScopePlanner(JsonMapper.builder().build(), List::of,
                request -> response("无法生成计划"));

        assertThatThrownBy(() -> planner.plan("提高亮度", project(), new Planner.Target(LAYER_ID, 24, 32)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void capturesReportedTokenUsageBeforeRejectingThePlan() {
        var generation = new Generation(new AssistantMessage("无法生成计划"));
        var metadata = ChatResponseMetadata.builder().usage(new DefaultUsage(320, 27)).build();
        var planner = new DashScopePlanner(JsonMapper.builder().build(), List::of,
                request -> new ChatResponse(List.of(generation), metadata));
        var recorded = new AtomicReference<List<Integer>>();

        assertThatThrownBy(() -> planner.plan("提高亮度", project(), new Planner.Target(LAYER_ID, 24, 32),
                (input, output) -> recorded.set(List.of(input, output))))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(recorded.get()).containsExactly(320, 27);
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static ProjectView project() {
        var layer = new Layer(LAYER_ID, UUID.randomUUID(), "示例图层", 0, 0, 0, true);
        return new ProjectView(UUID.randomUUID(), "示例项目", 1,
                new CanvasDocument(1, 24, 32, List.of(layer)), false, false);
    }
}
