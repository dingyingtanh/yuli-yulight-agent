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
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 为手动修图和 Agent 执行提供统一工具定义、参数校验及图层操作。 */
@Service
public class ToolRegistry {

    private static final List<Definition> TOOLS = List.of(
            new Definition("crop", "裁剪图层", List.of(
                    Field.integer("x", 0, 8191), Field.integer("y", 0, 8191),
                    Field.integer("width", 1, 8192), Field.integer("height", 1, 8192))),
            new Definition("rotate", "旋转图层", List.of(Field.number("degrees", -360, 360, true))),
            new Definition("adjust", "调节亮度和饱和度", List.of(
                    Field.number("brightness", -100, 100, false), Field.number("saturation", -100, 100, false))),
            new Definition("move", "移动图层", List.of(
                    Field.number("x", -32_768, 32_768, true), Field.number("y", -32_768, 32_768, true))),
            new Definition("visibility", "设置图层可见性", List.of(new Field("visible", "boolean", 0, 0, true))),
            new Definition("reorder", "重排图层", List.of(Field.integer("index", 0, 31)))
    );

    private final AssetService assets;

    ToolRegistry(AssetService assets) {
        this.assets = assets;
    }

    /** 返回已启用工具及共同使用的 JSON Schema。 */
    public List<ToolDescriptor> descriptors() {
        return TOOLS.stream().map(Definition::descriptor).toList();
    }

    /** 校验工具和参数，拒绝未声明参数、错误类型和超出范围的值。 */
    public void validate(String toolId, Map<String, Object> params) {
        Definition tool = TOOLS.stream().filter(candidate -> candidate.id().equals(toolId)).findFirst()
                .orElseThrow(() -> invalid("UNKNOWN_TOOL", "当前不支持该工具"));
        if (params == null || params.isEmpty()) {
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

    /** 对当前画布的指定图层执行一次工具，调用者负责提交新版本。 */
    public CanvasDocument execute(String owner, ProjectView project, UUID layerId, String toolId,
                                  Map<String, Object> params) {
        validate(toolId, params);
        var document = project.document();
        var layers = new ArrayList<>(document.layers());
        int currentIndex = findLayer(layers, layerId);
        Layer layer = layers.get(currentIndex);
        switch (toolId) {
            case "crop" -> layers.set(currentIndex, crop(owner, layer, params));
            case "adjust" -> layers.set(currentIndex, adjust(owner, layer, params));
            case "rotate" -> layers.set(currentIndex, rotate(owner, layer, number(params, "degrees")));
            case "move" -> layers.set(currentIndex, new Layer(layer.id(), layer.assetId(), layer.name(),
                    number(params, "x"), number(params, "y"), layer.rotation(), layer.visible()));
            case "visibility" -> layers.set(currentIndex, new Layer(layer.id(), layer.assetId(), layer.name(),
                    layer.x(), layer.y(), layer.rotation(), (Boolean) params.get("visible")));
            case "reorder" -> reorder(layers, currentIndex, (int) number(params, "index"));
            default -> throw new IllegalStateException("工具未实现：" + toolId);
        }
        return new CanvasDocument(document.schemaVersion(), document.width(), document.height(), layers);
    }

    private Layer crop(String owner, Layer layer, Map<String, Object> params) {
        int x = (int) number(params, "x");
        int y = (int) number(params, "y");
        BufferedImage cropped;
        try {
            cropped = RasterEditor.crop(assets.readPixels(owner, layer.assetId()), x, y, (int) number(params, "width"),
                    (int) number(params, "height"));
        } catch (IllegalArgumentException ex) {
            throw invalid("INVALID_CROP", ex.getMessage());
        }
        var asset = assets.createProcessed(owner, cropped);
        Offset offset = rotatedOffset(x, y, layer.rotation());
        return new Layer(layer.id(), asset.id(), layer.name(), layer.x() + offset.x(), layer.y() + offset.y(),
                layer.rotation(), layer.visible());
    }

    private Layer rotate(String owner, Layer layer, double degrees) {
        var asset = assets.get(owner, layer.assetId());
        double rotation = (layer.rotation() + degrees) % 360;
        Offset previousCenter = rotatedOffset(asset.width() / 2.0, asset.height() / 2.0, layer.rotation());
        Offset nextCenter = rotatedOffset(asset.width() / 2.0, asset.height() / 2.0, rotation);
        return new Layer(layer.id(), layer.assetId(), layer.name(), layer.x() + previousCenter.x() - nextCenter.x(),
                layer.y() + previousCenter.y() - nextCenter.y(), rotation, layer.visible());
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
        return new Layer(layer.id(), asset.id(), layer.name(), layer.x(), layer.y(), layer.rotation(), layer.visible());
    }

    private static int findLayer(List<Layer> layers, UUID layerId) {
        for (int index = 0; index < layers.size(); index++) {
            if (Objects.equals(layers.get(index).id(), layerId)) {
                return index;
            }
        }
        throw invalid("LAYER_NOT_FOUND", "目标图层已不存在");
    }

    private static void reorder(List<Layer> layers, int oldIndex, int newIndex) {
        if (newIndex >= layers.size()) {
            throw invalid("INVALID_LAYER_INDEX", "图层顺序超出了有效范围");
        }
        Layer layer = layers.remove(oldIndex);
        layers.add(newIndex, layer);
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
            schema.put("minProperties", 1);
            schema.put("additionalProperties", false);
            return new ToolDescriptor(id, label, schema);
        }
    }

    private record Field(String name, String type, double minimum, double maximum, boolean required) {

        static Field integer(String name, int minimum, int maximum) {
            return new Field(name, "integer", minimum, maximum, true);
        }

        static Field number(String name, int minimum, int maximum, boolean required) {
            return new Field(name, "number", minimum, maximum, required);
        }

        boolean accepts(Object value) {
            if ("boolean".equals(type)) {
                return value instanceof Boolean;
            }
            if (!(value instanceof Number number)) {
                return false;
            }
            double numeric = number.doubleValue();
            return numeric >= minimum && numeric <= maximum && (!"integer".equals(type) || numeric == Math.rint(numeric));
        }

        Map<String, Object> schema() {
            return "boolean".equals(type) ? Map.of("type", type)
                    : Map.of("type", type, "minimum", minimum, "maximum", maximum);
        }
    }
}
