package com.yuli.yulight.tool;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.editor.CanvasDocument;
import com.yuli.yulight.editor.Layer;
import com.yuli.yulight.editor.ProjectView;
import com.yuli.yulight.web.ApiException;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 为手动修图和 Agent 执行提供统一工具定义、参数校验及图层操作。 */
@Service
public class ToolRegistry {

    private static final int MAX_LAYERS = 32;
    private static final int MAX_NAME_LENGTH = 120;
    private static final double MAX_POSITION = 2_000_000;
    private static final int MAX_SIDE = 8_192;
    // 计划预检跟踪图层数量、位置和各素材的像素尺寸。锁定和裁剪整张画布必须手动操作。
    private static final Set<String> PLAN_TOOLS = Set.of("crop", "rotate", "adjust", "move", "transform",
            "visibility", "opacity", "reorder", "rename", "duplicate", "remove");
    private static final List<Field> CROP_FIELDS = List.of(
            Field.integer("x", 0, MAX_SIDE - 1), Field.integer("y", 0, MAX_SIDE - 1),
            Field.integer("width", 1, MAX_SIDE), Field.integer("height", 1, MAX_SIDE));

    private static final List<Definition> TOOLS = List.of(
            new Definition("crop", "裁剪图层", CROP_FIELDS),
            new Definition("cropCanvas", "裁剪画布", CROP_FIELDS),
            new Definition("rotate", "旋转图层", List.of(Field.number("degrees", -360, 360, true))),
            new Definition("adjust", "调节亮度和饱和度", List.of(
                    Field.number("brightness", -100, 100, false), Field.number("saturation", -100, 100, false))),
            new Definition("move", "移动图层", List.of(Field.position("x"), Field.position("y"))),
            new Definition("transform", "设置图层位置、旋转和缩放", List.of(
                    Field.position("x"), Field.position("y"), Field.number("rotation", -360, 360, true),
                    Field.number("scaleX", 0.01, 100, true), Field.number("scaleY", 0.01, 100, true))),
            new Definition("opacity", "设置图层不透明度", List.of(Field.number("opacity", 0, 1, true))),
            new Definition("lock", "锁定或解锁图层", List.of(new Field("locked", "boolean", 0, 0, true))),
            new Definition("visibility", "设置图层可见性", List.of(new Field("visible", "boolean", 0, 0, true))),
            new Definition("reorder", "重排图层", List.of(Field.integer("index", 0, MAX_LAYERS - 1))),
            new Definition("rename", "重命名图层", List.of(new Field("name", "string", 1, MAX_NAME_LENGTH, true))),
            new Definition("duplicate", "复制图层到原图层上方", List.of()),
            new Definition("remove", "移除图层，保留素材", List.of())
    );

    private final AssetService assets;

    ToolRegistry(AssetService assets) {
        this.assets = assets;
    }

    /** 返回已启用工具及共同使用的 JSON Schema。 */
    public List<ToolDescriptor> descriptors() {
        return TOOLS.stream().map(Definition::descriptor).toList();
    }

    /** 只向规划模型公开可在计划阶段完整校验的图层操作。 */
    public List<ToolDescriptor> planDescriptors() {
        return TOOLS.stream().filter(tool -> PLAN_TOOLS.contains(tool.id())).map(Definition::descriptor).toList();
    }

    /** 生成与执行计划时均检查工具白名单，拒绝计划修改锁定状态或裁剪整个画布。 */
    public void requirePlanTool(String toolId) {
        if (!PLAN_TOOLS.contains(toolId)) {
            throw invalid("INVALID_PLAN", "计划包含未开放给 AI 的工具，请改用手动编辑");
        }
    }

    /** 校验工具和参数，拒绝未声明参数、错误类型和超出范围的值。 */
    public void validate(String toolId, Map<String, Object> params) {
        Definition tool = TOOLS.stream().filter(candidate -> candidate.id().equals(toolId)).findFirst()
                .orElseThrow(() -> invalid("UNKNOWN_TOOL", "当前不支持该工具"));
        if (params == null || (params.isEmpty() && !tool.fields().isEmpty())) {
            throw invalid("INVALID_TOOL_PARAMETERS", "请提供工具参数");
        }
        for (String name : params.keySet()) {
            if (tool.fields().stream().noneMatch(field -> field.name().equals(name))) {
                throw invalid("INVALID_TOOL_PARAMETERS", "存在未声明的工具参数");
            }
        }
        for (Field field : tool.fields()) {
            if (params.containsKey(field.name())) {
                if (!field.accepts(params.get(field.name()))) {
                    throw invalid("INVALID_TOOL_PARAMETERS", "工具参数的类型或取值范围不合法：" + field.name());
                }
            } else if (field.required()) {
                throw invalid("INVALID_TOOL_PARAMETERS", "缺少工具参数：" + field.name());
            }
        }
    }

    /** 按执行前的图层数校验本步参数并返回执行后的图层数。越界时返回 422，不读写素材。 */
    public int validateAndCountLayers(String toolId, Map<String, Object> params, int layerCount) {
        validate(toolId, params);
        return switch (toolId) {
            case "duplicate" -> {
                if (layerCount >= MAX_LAYERS) {
                    throw invalid("LAYER_LIMIT_REACHED", "画布最多包含 32 个图层");
                }
                yield layerCount + 1;
            }
            case "remove" -> {
                if (layerCount <= 1) {
                    throw invalid("LAST_LAYER", "画布至少保留一个图层");
                }
                yield layerCount - 1;
            }
            case "reorder" -> {
                if (number(params, "index") >= layerCount) {
                    throw invalid("INVALID_LAYER_INDEX", "图层顺序超出了有效范围");
                }
                yield layerCount;
            }
            default -> layerCount;
        };
    }

    /**
     * 手动提交、计划预检和后台执行共用的校验。layerCount 为本步执行前的图层数，返回执行后的数量。
     * 锁定层只接受手动解锁。画布裁剪会移动所有层，因此需要所有层均已解锁。
     */
    public int validateStep(CanvasDocument document, UUID layerId, String toolId, Map<String, Object> params, int layerCount) {
        Layer layer = document.layers().get(findLayer(document.layers(), layerId));
        if (layer.locked() && !("lock".equals(toolId) && params != null && Boolean.FALSE.equals(params.get("locked")))) {
            throw invalid("LAYER_LOCKED", "图层已锁定，请先手动解锁");
        }
        int count = validateAndCountLayers(toolId, params, layerCount);
        if ("cropCanvas".equals(toolId)) {
            if (document.layers().stream().anyMatch(Layer::locked)) {
                throw invalid("LAYER_LOCKED", "画布中有锁定的图层，请先解锁再裁剪画布");
            }
            double x = number(params, "x");
            double y = number(params, "y");
            if (x + number(params, "width") > document.width() || y + number(params, "height") > document.height()) {
                throw invalid("INVALID_CANVAS_CROP", "裁剪区域超出画布范围");
            }
            for (Layer item : document.layers()) {
                requirePosition(item.x() - x, item.y() - y);
            }
        }
        return count;
    }

    /** 计划预检中的图层几何状态。宽高为本步输入素材的原始像素尺寸，素材 ID 始终指向原图。 */
    public record PlanLayer(Layer layer, int width, int height) {

        /** 用已校验的参数推算下一步的坐标和裁剪范围。沿用实际执行的变换，不读写像素。 */
        public PlanLayer after(String toolId, Map<String, Object> params) {
            if ("crop".equals(toolId)) {
                int x = (int) number(params, "x");
                int y = (int) number(params, "y");
                int w = (int) number(params, "width");
                int h = (int) number(params, "height");
                if (x + w > width || y + h > height) {
                    throw invalid("INVALID_PLAN", "裁剪区域超出当前图层的素材范围（" + width + " × " + height + " 像素）");
                }
                Offset origin = cropOrigin(layer, x, y);
                return new PlanLayer(layer.withAsset(layer.assetId(), origin.x(), origin.y()), w, h);
            }
            Layer next = switch (toolId) {
                case "rotate" -> rotate(layer, width, height, number(params, "degrees"));
                case "move", "transform" -> reposition(layer, toolId, params);
                default -> layer;
            };
            return new PlanLayer(next, width, height);
        }
    }

    /** 手动工具入队前校验本人画布。仅在原点可能越界时提前计算裁剪或旋转结果，不读取像素。 */
    public void validateManualStep(String owner, CanvasDocument document, UUID layerId, String toolId, Map<String, Object> params) {
        validateStep(document, layerId, toolId, params, document.layers().size());
        if (!"crop".equals(toolId) && !"rotate".equals(toolId)) {
            return;
        }
        Layer layer = document.layers().get(findLayer(document.layers(), layerId));
        // 两种操作的偏移均不超过缩放后素材的对角线。用宽高之和保守估计，常规位置无需查询素材尺寸。
        double maxShift = MAX_SIDE * (layer.scaleX() + layer.scaleY());
        if (Math.max(Math.abs(layer.x()), Math.abs(layer.y())) + maxShift <= MAX_POSITION) {
            return;
        }
        if ("rotate".equals(toolId)) {
            rotate(owner, layer, number(params, "degrees"));
        } else {
            cropOrigin(layer, number(params, "x"), number(params, "y"));
        }
    }

    /** 对当前画布的指定图层执行一次工具，调用者负责提交新版本。 */
    public CanvasDocument execute(String owner, ProjectView project, UUID layerId, String toolId,
                                  Map<String, Object> params) {
        var document = project.document();
        validateStep(document, layerId, toolId, params, document.layers().size());
        var layers = new ArrayList<>(document.layers());
        int currentIndex = findLayer(layers, layerId);
        Layer layer = layers.get(currentIndex);
        int width = document.width();
        int height = document.height();
        switch (toolId) {
            case "crop" -> layers.set(currentIndex, crop(owner, layer, params));
            case "cropCanvas" -> {
                double x = number(params, "x");
                double y = number(params, "y");
                width = (int) number(params, "width");
                height = (int) number(params, "height");
                layers.replaceAll(item -> item.transformed(item.x() - x, item.y() - y,
                        item.rotation(), item.scaleX(), item.scaleY()));
            }
            case "adjust" -> layers.set(currentIndex, adjust(owner, layer, params));
            case "rotate" -> layers.set(currentIndex, rotate(owner, layer, number(params, "degrees")));
            case "move", "transform" -> layers.set(currentIndex, reposition(layer, toolId, params));
            case "opacity" -> layers.set(currentIndex, layer.withOpacity(number(params, "opacity")));
            case "lock" -> layers.set(currentIndex, layer.withLock((Boolean) params.get("locked")));
            case "visibility" -> layers.set(currentIndex, layer.withVisibility((Boolean) params.get("visible")));
            case "reorder" -> {
                layers.remove(currentIndex);
                layers.add((int) number(params, "index"), layer);
            }
            case "rename" -> layers.set(currentIndex, layer.withIdentity(layer.id(), ((String) params.get("name")).strip()));
            case "duplicate" -> layers.add(currentIndex + 1, layer.withIdentity(UUID.randomUUID(), copyName(layers, layer.name())));
            case "remove" -> layers.remove(currentIndex);
            default -> throw new IllegalStateException("工具未实现：" + toolId);
        }
        int schema = document.schemaVersion() == 1 ? CanvasDocument.CURRENT_SCHEMA : document.schemaVersion();
        return new CanvasDocument(schema, width, height, layers);
    }

    private Layer crop(String owner, Layer layer, Map<String, Object> params) {
        int x = (int) number(params, "x");
        int y = (int) number(params, "y");
        Offset origin = cropOrigin(layer, x, y);
        BufferedImage cropped;
        try {
            cropped = RasterEditor.crop(assets.readPixels(owner, layer.assetId()), x, y, (int) number(params, "width"),
                    (int) number(params, "height"));
        } catch (IllegalArgumentException ex) {
            throw invalid("INVALID_CROP", ex.getMessage());
        }
        var asset = assets.createProcessed(owner, cropped);
        return layer.withAsset(asset.id(), origin.x(), origin.y());
    }

    private static Offset cropOrigin(Layer layer, double x, double y) {
        Offset offset = rotatedOffset(x * layer.scaleX(), y * layer.scaleY(), layer.rotation());
        return requirePosition(layer.x() + offset.x(), layer.y() + offset.y());
    }

    private static Layer reposition(Layer layer, String toolId, Map<String, Object> params) {
        double x = number(params, "x");
        double y = number(params, "y");
        return "move".equals(toolId)
                ? layer.transformed(x, y, layer.rotation(), layer.scaleX(), layer.scaleY())
                : layer.transformed(x, y, number(params, "rotation"), number(params, "scaleX"), number(params, "scaleY"));
    }

    private Layer rotate(String owner, Layer layer, double degrees) {
        var asset = assets.get(owner, layer.assetId());
        return rotate(layer, asset.width(), asset.height(), degrees);
    }

    private static Layer rotate(Layer layer, int width, int height, double degrees) {
        double rotation = (layer.rotation() + degrees) % 360;
        double halfWidth = width * layer.scaleX() / 2.0;
        double halfHeight = height * layer.scaleY() / 2.0;
        Offset previousCenter = rotatedOffset(halfWidth, halfHeight, layer.rotation());
        Offset nextCenter = rotatedOffset(halfWidth, halfHeight, rotation);
        Offset origin = requirePosition(layer.x() + (previousCenter.x() - nextCenter.x()),
                layer.y() + (previousCenter.y() - nextCenter.y()));
        return layer.transformed(origin.x(), origin.y(), rotation, layer.scaleX(), layer.scaleY());
    }

    private static Offset requirePosition(double x, double y) {
        if (!(Math.abs(x) <= MAX_POSITION && Math.abs(y) <= MAX_POSITION)) {
            throw invalid("LAYER_POSITION_OUT_OF_RANGE", "操作后图层坐标将超出 ±2,000,000，请先将图层移近画布再试");
        }
        return new Offset(x, y);
    }

    private static Offset rotatedOffset(double x, double y, double degrees) {
        double radians = Math.toRadians(degrees);
        double sine = Math.sin(radians);
        double cosine = Math.cos(radians);
        return new Offset(x * cosine - y * sine, x * sine + y * cosine);
    }

    private Layer adjust(String owner, Layer layer, Map<String, Object> params) {
        var image = RasterEditor.adjust(assets.readPixels(owner, layer.assetId()), number(params, "brightness"),
                number(params, "saturation"));
        var asset = assets.createProcessed(owner, image);
        return layer.withAsset(asset.id(), layer.x(), layer.y());
    }

    private static int findLayer(List<Layer> layers, UUID layerId) {
        for (int index = 0; index < layers.size(); index++) {
            if (Objects.equals(layers.get(index).id(), layerId)) {
                return index;
            }
        }
        throw invalid("LAYER_NOT_FOUND", "目标图层已不存在");
    }

    private static String copyName(List<Layer> layers, String original) {
        for (int copy = 1; ; copy++) {
            String suffix = copy == 1 ? " 副本" : " 副本 " + copy;
            int end = Math.min(original.length(), MAX_NAME_LENGTH - suffix.length());
            if (end > 0 && Character.isHighSurrogate(original.charAt(end - 1))) {
                end--;
            }
            String name = original.substring(0, end).stripTrailing() + suffix;
            if (layers.stream().noneMatch(layer -> layer.name().equals(name))) {
                return name;
            }
        }
    }

    private static double number(Map<String, Object> params, String name) {
        return ((Number) params.getOrDefault(name, 0)).doubleValue();
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
    }

    private record Offset(double x, double y) {
    }

    private record Definition(String id, String label, List<Field> fields) {

        ToolDescriptor descriptor() {
            var properties = new LinkedHashMap<String, Object>();
            var required = new ArrayList<String>();
            for (Field field : fields) {
                properties.put(field.name(), field.schema());
                if (field.required()) {
                    required.add(field.name());
                }
            }
            var schema = new LinkedHashMap<String, Object>();
            schema.put("type", "object");
            schema.put("properties", properties);
            schema.put("required", required);
            schema.put("minProperties", fields.isEmpty() ? 0 : 1);
            schema.put("additionalProperties", false);
            return new ToolDescriptor(id, label, schema);
        }
    }

    private record Field(String name, String type, double minimum, double maximum, boolean required) {

        static Field position(String name) {
            return number(name, -MAX_POSITION, MAX_POSITION, true);
        }

        static Field integer(String name, int minimum, int maximum) {
            return new Field(name, "integer", minimum, maximum, true);
        }

        static Field number(String name, double minimum, double maximum, boolean required) {
            return new Field(name, "number", minimum, maximum, required);
        }

        boolean accepts(Object value) {
            if ("boolean".equals(type)) {
                return value instanceof Boolean;
            }
            if ("string".equals(type)) {
                if (!(value instanceof String text)) {
                    return false;
                }
                String stripped = text.strip();
                return stripped.length() >= minimum && stripped.length() <= maximum
                        && stripped.codePoints().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.SURROGATE);
            }
            if (!(value instanceof Number number)) {
                return false;
            }
            double numeric = number.doubleValue();
            return numeric >= minimum && numeric <= maximum && (!"integer".equals(type) || numeric == Math.rint(numeric));
        }

        Map<String, Object> schema() {
            return switch (type) {
                case "boolean" -> Map.of("type", type);
                case "string" -> Map.of("type", type, "minLength", (int) minimum, "maxLength", (int) maximum);
                default -> Map.of("type", type, "minimum", minimum, "maximum", maximum);
            };
        }
    }
}
