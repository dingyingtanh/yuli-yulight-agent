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
    private static final String TARGET = "(?:(?:当前选中|当前|选中)的?)?图层";
    private static final Pattern DUPLICATE = Pattern.compile("复制\\s*" + TARGET);
    private static final Pattern REMOVE = Pattern.compile("(?:移除|删除)\\s*" + TARGET);
    private static final Pattern MANUAL_LOCK = Pattern.compile("锁定|解锁|上锁|\\b(?:un)?lock(?:ed|ing)?\\b");
    private static final Pattern OPACITY = Pattern.compile("请?先?(?:把|将)?\\s*(?:" + TARGET
            + "的?\\s*)?不透明度\\s*(?:设置为|设为|调为|调到|改为)?\\s*(\\d{1,3})\\s*[%％]");
    private static final Pattern RENAME = Pattern.compile("(?:(?:把|将)?\\s*" + TARGET
            + "\\s*)?(?:重命名|改名)(?:为|成)\\s*(.+)");

    @Override
    public String modelName() {
        return "mock";
    }

    @Override
    public List<PlanStep> plan(String instruction, ProjectView project, Target target) {
        UUID layer = target.layerId();
        int width = target.width();
        int height = target.height();
        List<PlanStep> steps = new ArrayList<>();
        for (String command : clauses(instruction)) {
            // 图层操作只匹配完整短句，避免把“不要再删除图层”当成指令或把名称中的“亮”当成调色。
            if (DUPLICATE.matcher(command).matches()) {
                add(steps, layer, "duplicate", Map.of());
                continue;
            }
            if (REMOVE.matcher(command).matches()) {
                add(steps, layer, "remove", Map.of());
                continue;
            }
            var rename = RENAME.matcher(command);
            if (rename.matches()) {
                String name = rename.group(1).strip();
                String closingQuote = switch (name.charAt(0)) {
                    case '“' -> "”";
                    case '「' -> "」";
                    case '"' -> "\"";
                    default -> null;
                };
                if (closingQuote != null) {
                    if (name.length() < 2 || !name.endsWith(closingQuote)) {
                        throw new IllegalArgumentException("请检查图层名称的引号，本地模式的名称中不能包含分句标点");
                    }
                    name = name.substring(1, name.length() - 1).strip();
                }
                add(steps, layer, "rename", Map.of("name", name));
                continue;
            }
            String clause = command.toLowerCase(Locale.ROOT);
            if (MANUAL_LOCK.matcher(clause).find() || contains(clause, "画布", "canvas")) {
                throw new IllegalArgumentException("请使用手动工具调整画布或锁定状态");
            }
            var opacity = OPACITY.matcher(command.strip());
            if (opacity.matches()) {
                add(steps, layer, "opacity", Map.of("opacity", Integer.parseInt(opacity.group(1)) / 100.0));
                continue;
            }
            if (contains(clause, "透明度")) {
                throw new IllegalArgumentException("请明确指定不透明度，例如“不透明度设为 50%”");
            }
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

    private List<String> clauses(String instruction) {
        List<String> parts = new ArrayList<>();
        for (String part : instruction.split("[，,。；;]")) {
            if (contains(part, "复制", "移除", "删除", "重命名", "改名", "副本")) {
                String command = part.strip().replaceFirst("^请?(?:先|然后|再)?\\s*", "");
                if (!DUPLICATE.matcher(command).matches() && !REMOVE.matcher(command).matches()
                        && !RENAME.matcher(command).matches()) {
                    throw new IllegalArgumentException("本地模式仅支持操作选中图层，请用逗号分隔各步并明确指定图层操作");
                }
                parts.add(command);
            } else {
                parts.addAll(List.of(part.split("然后|再|(?i)\\bthen\\b")));
            }
        }
        return parts;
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
