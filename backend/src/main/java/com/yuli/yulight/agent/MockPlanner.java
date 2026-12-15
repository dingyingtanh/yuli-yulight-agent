package com.yuli.yulight.agent;

import com.yuli.yulight.editor.ProjectView;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
@ConditionalOnProperty(name = "yulight.provider.type", havingValue = "mock")
final class MockPlanner implements Planner {

    private static final Pattern PERCENT = Pattern.compile("(\\d{1,2})\\s*[%％]");
    private static final Pattern DEGREES = Pattern.compile("(-?\\d{1,3})\\s*(?:度|°|degrees?)");

    @Override
    public List<PlanStep> plan(String instruction, ProjectView project, Target target) {
        UUID layer = target.layerId();
        int width = target.width();
        int height = target.height();
        List<PlanStep> steps = new ArrayList<>();
        String normalized = instruction.toLowerCase(Locale.ROOT);
        for (String clause : normalized.split("[，,。；;]|然后|再|\\bthen\\b")) {
            if (contains(clause, "裁剪", "裁掉", "剪掉", "crop")) {
                int factor = number(PERCENT, clause, 10);
                boolean vertical = contains(clause, "顶部", "上侧", "底部", "下侧", "top", "bottom");
                int pixels = Math.clamp((vertical ? height : width) * factor / 100, 0,
                        (vertical ? height : width) - 1);
                int x = !vertical && contains(clause, "左", "left") ? pixels : 0;
                int y = vertical && contains(clause, "顶", "上", "top") ? pixels : 0;
                width -= vertical ? 0 : pixels;
                height -= vertical ? pixels : 0;
                add(steps, layer, "crop", Map.of("x", x, "y", y, "width", width, "height", height));
            }
            if (contains(clause, "旋转", "rotate")) {
                int angle = number(DEGREES, clause, 90);
                add(steps, layer, "rotate", Map.of("degrees", contains(clause, "逆时针", "counterclockwise")
                        ? -Math.abs(angle) : angle));
            }
            boolean brightness = contains(clause, "亮", "暗", "bright", "dark");
            boolean saturation = contains(clause, "饱和度", "saturation");
            if (brightness || saturation) {
                int amount = number(PERCENT, clause, 15);
                int direction = contains(clause, "降低", "调低", "暗", "less", "lower", "dark") ? -1 : 1;
                add(steps, layer, "adjust", Map.of("brightness", brightness ? amount * direction : 0,
                        "saturation", saturation ? amount * direction : 0));
            }
        }
        return List.copyOf(steps);
    }

    private void add(List<PlanStep> steps, UUID layer, String tool, Map<String, Object> parameters) {
        List<String> dependency = steps.isEmpty() ? List.of() : List.of(steps.getLast().id());
        steps.add(new PlanStep("step-" + (steps.size() + 1), tool, layer, parameters, dependency));
    }

    private boolean contains(String input, String... words) {
        for (String word : words) {
            if (input.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private int number(Pattern pattern, String clause, int fallback) {
        var match = pattern.matcher(clause);
        return match.find() ? Integer.parseInt(match.group(1)) : fallback;
    }
}
