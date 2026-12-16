package com.yuli.yulight.tool;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.asset.AssetView;
import com.yuli.yulight.editor.CanvasDocument;
import com.yuli.yulight.editor.Layer;
import com.yuli.yulight.editor.ProjectView;
import com.yuli.yulight.web.ApiException;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LayerTransformTest {

    private final AssetService assets = mock(AssetService.class);
    private final ToolRegistry tools = new ToolRegistry(assets);
    private final Layer source = new Layer(UUID.randomUUID(), UUID.randomUUID(), "主体",
            10, 20, 90, true, 2, 0.5, 0.4, false);
    private final ProjectView project = new ProjectView(UUID.randomUUID(), "海报", 1,
            new CanvasDocument(2, 100, 80, List.of(source)), false, false);

    @Test
    void transformSetsAbsoluteCoordinatesAndValidatesClosedRanges() {
        var transformed = apply("transform", Map.of("x", -7.5, "y", 12.25, "rotation", -45,
                "scaleX", 0.01, "scaleY", 100));
        assertEquals(new Layer(source.id(), source.assetId(), source.name(), -7.5, 12.25, -45,
                true, 0.01, 100, 0.4, false), transformed);
        for (double angle : List.of(-360.0, 360.0)) {
            tools.validate("transform", Map.of("x", -2_000_000, "y", 2_000_000, "rotation", angle,
                    "scaleX", 1, "scaleY", 1));
        }
        for (double scale : List.of(-1.0, 0.009, 100.01, Double.NaN, Double.POSITIVE_INFINITY)) {
            invalid("transform", Map.of("x", 0, "y", 0, "rotation", 0, "scaleX", scale, "scaleY", 1));
        }
        invalid("transform", Map.of("x", 0, "y", 0, "rotation", 0, "scaleX", 1));
        invalid("transform", Map.of("x", 0, "y", 0, "rotation", 361, "scaleX", 1, "scaleY", 1));
        invalid("transform", Map.of("x", 0, "y", 0, "rotation", 0, "scaleX", 1, "scaleY", 0));
        invalid("move", Map.of("x", 2_000_001, "y", 0));
        invalid("opacity", Map.of("opacity", -0.01));
        invalid("opacity", Map.of("opacity", 1.01));
        invalid("lock", Map.of("locked", "false"));
        invalid("cropCanvas", Map.of("x", 0.5, "y", 0, "width", 10, "height", 1));
        invalid("cropCanvas", Map.of("x", 0, "y", 0, "width", 0, "height", 1));
        assertEquals(0.0, apply("opacity", Map.of("opacity", 0)).opacity());
        assertEquals(1.0, apply("opacity", Map.of("opacity", 1)).opacity());
    }

    @Test
    void planDescriptorsExposeOnlyTheAllowedNewTools() {
        assertThat(tools.descriptors()).extracting(ToolDescriptor::id)
                .contains("transform", "opacity", "lock", "cropCanvas");
        assertThat(tools.planDescriptors()).extracting(ToolDescriptor::id)
                .contains("transform", "opacity").doesNotContain("lock", "cropCanvas");
    }

    @Test
    void layerCropUsesScaledLocalPixelsAndRotationPreservesTheScaledCenter() {
        var output = new AssetView(UUID.randomUUID(), "image/png", 8, 5, "/result");
        when(assets.readPixels("owner", source.assetId())).thenReturn(new BufferedImage(16, 12, BufferedImage.TYPE_INT_ARGB));
        when(assets.createProcessed(eq("owner"), any())).thenReturn(output);
        when(assets.get("owner", source.assetId())).thenReturn(
                new AssetView(source.assetId(), "image/png", 16, 12, "/original"));

        // 裁剪偏移 (2,4) 先缩放为 (4,2)，再顺时针旋转 90 度得到 (-2,4)。
        var cropped = apply("crop", Map.of("x", 2, "y", 4, "width", 8, "height", 5));
        assertEquals(output.id(), cropped.assetId());
        assertEquals(8, cropped.x(), 1e-9);
        assertEquals(24, cropped.y(), 1e-9);
        var rotated = apply("rotate", Map.of("degrees", 90));
        // 缩放后图片尺寸为 32 × 6，画布上的中心 (7,36) 始终不变。
        assertEquals(180, rotated.rotation(), 1e-9);
        assertEquals(23, rotated.x(), 1e-9);
        assertEquals(39, rotated.y(), 1e-9);
        var adjusted = apply("adjust", Map.of("brightness", 10));
        for (var layer : List.of(cropped, rotated, adjusted)) {
            assertAppearance(layer);
        }
    }

    @Test
    void rejectsDerivedPositionsBeyondEditableBoundsBeforeCreatingAssets() {
        var edge = new Layer(UUID.randomUUID(), source.assetId(), "边界图层", -2_000_000, 2_000_000,
                90, false, 2, 0.5, 1, false);
        var canvas = new CanvasDocument(2, 100, 80, List.of(source, edge));
        var view = new ProjectView(project.id(), project.title(), 2, canvas, true, false);
        when(assets.get("owner", edge.assetId())).thenReturn(
                new AssetView(edge.assetId(), "image/png", 16, 12, "/original"));

        // 裁画布时未选中的隐藏层也会平移。裁图层和绕中心旋转时则要计算缩放、旋转后的原点。
        for (String tool : List.of("cropCanvas", "crop", "rotate")) {
            UUID target = tool.equals("cropCanvas") ? source.id() : edge.id();
            Map<String, Object> params = tool.equals("rotate") ? Map.of("degrees", 90)
                    : Map.of("x", 1, "y", 0, "width", 8, "height", 5);
            var error = assertThrows(ApiException.class, () -> tools.validateManualStep("owner", canvas, target, tool, params));
            assertEquals(422, error.status().value());
            assertEquals("LAYER_POSITION_OUT_OF_RANGE", error.code());
            assertEquals(error.code(), assertThrows(ApiException.class,
                    () -> tools.execute("owner", view, target, tool, params)).code());
        }
        verify(assets, never()).readPixels(any(), any());
        verify(assets, never()).createProcessed(any(), any());
    }

    @Test
    void existingLayerToolsAndLockRoundTripKeepScaleAndOpacity() {
        for (var changed : List.of(apply("move", Map.of("x", 6, "y", 8)),
                apply("rename", Map.of("name", "背景")), apply("visibility", Map.of("visible", false)),
                apply("duplicate", Map.of()))) {
            assertAppearance(changed);
            assertEquals(source.rotation(), changed.rotation());
        }
        var locked = apply("lock", Map.of("locked", true));
        assertTrue(locked.locked());
        var view = new ProjectView(project.id(), project.title(), 2,
                new CanvasDocument(2, 100, 80, List.of(locked)), true, false);
        assertEquals("LAYER_LOCKED", assertThrows(ApiException.class,
                () -> tools.execute("owner", view, locked.id(), "opacity", Map.of("opacity", 1))).code());
        assertEquals(source, tools.execute("owner", view, locked.id(), "lock", Map.of("locked", false)).layers().getFirst());
    }

    @Test
    void canvasCropReorderAndRemovalPreserveRemainingLayerAttributes() {
        var copy = apply("duplicate", Map.of());
        var both = new ProjectView(project.id(), project.title(), 2,
                new CanvasDocument(2, 100, 80, List.of(source, copy)), true, false);
        assertEquals(List.of(copy, source),
                tools.execute("owner", both, source.id(), "reorder", Map.of("index", 1)).layers());
        assertEquals(List.of(source), tools.execute("owner", both, copy.id(), "remove", Map.of()).layers());
        var cropped = tools.execute("owner", both, source.id(), "cropCanvas",
                Map.of("x", 25, "y", 5, "width", 75, "height", 75));
        assertEquals(2, cropped.layers().size());
        for (var layer : cropped.layers()) {
            assertAppearance(layer);
            assertEquals(-15, layer.x());
            assertEquals(15, layer.y());
            assertEquals(source.rotation(), layer.rotation());
            assertEquals(source.assetId(), layer.assetId());
        }
    }

    private Layer apply(String tool, Map<String, Object> params) {
        return tools.execute("owner", project, source.id(), tool, params).layers().getLast();
    }

    private void invalid(String tool, Map<String, Object> params) {
        assertEquals("INVALID_TOOL_PARAMETERS", assertThrows(ApiException.class, () -> tools.validate(tool, params)).code());
    }

    private void assertAppearance(Layer layer) {
        assertEquals(source.scaleX(), layer.scaleX());
        assertEquals(source.scaleY(), layer.scaleY());
        assertEquals(source.opacity(), layer.opacity());
        assertFalse(layer.locked());
    }
}
