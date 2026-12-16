package com.yuli.yulight.provider;

import com.yuli.yulight.agent.Planner;
import com.yuli.yulight.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ProviderConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(DashScopeImageProvider.class, DashScopePlanner.class, MockImageProvider.class)
            .withBean(JsonMapper.class, () -> JsonMapper.builder().build())
            .withBean(ToolRegistry.class, () -> mock(ToolRegistry.class));

    @Test
    void selectsDashScopeForImageGenerationAndPlanningByDefault() {
        contextRunner.withPropertyValues("DASHSCOPE_API_KEY=offline-test-key",
                "yulight.provider.image-model=offline-test-model").run(context -> {
            assertThat(context).hasSingleBean(ImageProvider.class).hasSingleBean(Planner.class);
            assertThat(context.getBean(ImageProvider.class)).isInstanceOf(DashScopeImageProvider.class);
            assertThat(context.getBean(ImageProvider.class).modelName()).isEqualTo("offline-test-model");
            assertThat(context.getBean(Planner.class)).isInstanceOf(DashScopePlanner.class);
        });
    }

    @Test
    void failsToStartWhenTheDashScopeKeyIsMissing() {
        contextRunner.withPropertyValues("DASHSCOPE_API_KEY=").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseMessage("使用百炼时必须配置 DASHSCOPE_API_KEY");
        });
    }
}
