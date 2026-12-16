package com.yuli.yulight.editor;

import com.yuli.yulight.web.ApiException;
import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionRasterTest {
    private final Layer original = new Layer(UUID.randomUUID(), UUID.randomUUID(), "原素材", 0, 0, 0, true);

    private CanvasDocument canvas(int width, int height, Layer layer) {
        return new CanvasDocument(CanvasDocument.CURRENT_SCHEMA, width, height, List.of(layer));
    }

    private RegionRaster select(BufferedImage source, RegionSelection rect) {
        return RegionRaster.select(canvas(source.getWidth(), source.getHeight(), original), original, source, rect);
    }

    @Test
    void rejectsOverflowInvalidGeometryAndSelectionsWithoutPixelCenters() {
        var source = image(4, 3, 0xFF112233);
        var doc = canvas(4, 3, original);
        var region = new RegionSelection(0, 0, 1, 1);
        for (var invalid : List.of(new RegionSelection(-1, 0, 1, 1), new RegionSelection(0, -1, 1, 1),
                new RegionSelection(0, 0, 1, 0), new RegionSelection(0, 0, -1, 1),
                new RegionSelection(3, 2, 2, 1), new RegionSelection(3, 2, 1, 2),
                new RegionSelection(1, 0, Integer.MAX_VALUE, 1), new RegionSelection(0, Integer.MAX_VALUE, 1, 2))) {
            assertEquals("INVALID_SELECTION", assertThrows(ApiException.class, () -> invalid.requireInside(doc)).code());
            assertEquals("INVALID_SELECTION", assertThrows(ApiException.class, () -> select(source, invalid)).code());
        }
        for (var invalid : List.of(original.transformed(0, 0, Double.NaN, 1, 1),
                original.transformed(Double.POSITIVE_INFINITY, 0, 0, 1, 1),
                original.transformed(0, 0, 0, -1, 1), original.transformed(0, 0, 0, 1, 0))) {
            assertThrows(ApiException.class, () -> RegionRaster.select(doc, invalid, source, region));
        }
        var zoomed = original.transformed(0, 0, 0, 3, 3);
        assertEquals("EMPTY_SELECTION", assertThrows(ApiException.class,
                () -> RegionRaster.select(doc, zoomed, source, region)).code());
    }

    @Test
    void exactQuarterTurnsIncludeOnlyTopAndLeftPixelCenters() {
        var source = image(3, 3, 0);
        for (var angle : List.of(0, 90, -90, 180, -180, 270, 360)) {
            // 让素材 (0,0) 的中心恰好位于画布 (3,3)，相邻像素落在选框边界或框外。
            var quadrant = AffineTransform.getQuadrantRotateInstance(angle / 90);
            var center = quadrant.transform(new Point2D.Double(.5, .5), null);
            var layer = original.transformed(3 - center.getX(), 3 - center.getY(), angle, 1, 1);
            var selected = RegionRaster.select(canvas(5, 5, layer), layer, source, new RegionSelection(3, 3, 1, 1));
            assertArrayEquals(new int[]{0, 0, 1, 1}, selected.box());
            assertEquals(1, selected.selectedPixels());
            var filled = selected.replace(image(1, 1, 0xff665544));
            assertEquals(0xff665544, filled.getRGB(0, 0), "旋转角度 " + angle);
            selected.verify(filled);
        }
    }

    @Test
    void rotatedCameraMatchesTheEvaluatedMaskAndPreservesBoundingBoxCorners() {
        // 与第 8 步相机实验相同的原图中心和倍率，整体平移使画布选框落在整像素。
        double cos = Math.cos(Math.PI / 6);
        var layer = original.transformed(384 - (1.2 * cos * 384 - .45 * 390),
                384 - (.6 * 384 + .9 * cos * 390), 30, 1.2, .9);
        var source = image(768, 768, 0x00123456);
        var candidate = image(768, 768, 0x80ABCDEF);
        var selected = RegionRaster.select(canvas(768, 768, layer), layer, source,
                new RegionSelection(298, 298, 172, 172));
        assertArrayEquals(new int[]{286, 260, 482, 520}, selected.box());
        assertEquals(27392, selected.selectedPixels());
        var result = selected.composite(candidate);
        assertEquals(0x00123456, result.getRGB(286, 260));
        assertEquals(0x80ABCDEF, result.getRGB(384, 390));
        assertEquals(0x00123456, source.getRGB(384, 390));
        assertEquals(0x80ABCDEF, candidate.getRGB(286, 260));
        selected.verify(result);
        result.setRGB(286, 260, 0x00123457);
        assertEquals("OUTSIDE_SELECTION_CHANGED", assertThrows(ApiException.class, () -> selected.verify(result)).code());
    }

    @Test
    void everyPixelMatchesForwardProjectionAfterPngRoundTrip() throws Exception {
        var source = image(39, 28, 0x00123456);
        var candidate = image(39, 28, 0x80ABCDEF);
        for (double angle : List.of(0.0, 23.0, -38.25, 90.0, 135.0, 180.0, -270.0)) {
            var layer = original.transformed(13.2, 14.56, angle, .51, 1.28);
            var selected = RegionRaster.select(canvas(25, 27, layer), layer, source, new RegionSelection(5, 7, 14, 18));
            var encoded = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(selected.composite(candidate), "png", encoded));
            var decoded = ImageIO.read(new ByteArrayInputStream(encoded.toByteArray()));
            selected.verify(decoded);
            var transform = AffineTransform.getTranslateInstance(layer.x(), layer.y());
            transform.rotate(Math.toRadians(angle));
            transform.scale(layer.scaleX(), layer.scaleY());
            int hits = 0;
            for (int y = 0; y < source.getHeight(); y++) {
                for (int x = 0; x < source.getWidth(); x++) {
                    var p = transform.transform(new Point2D.Double(x + .5, y + .5), null);
                    boolean inside = p.getX() >= 5 && p.getX() < 19 && p.getY() >= 7 && p.getY() < 25;
                    if (inside) hits++;
                    assertEquals(inside ? candidate.getRGB(x, y) : source.getRGB(x, y), decoded.getRGB(x, y));
                }
            }
            assertEquals(hits, selected.selectedPixels());
        }
    }

    @Test
    void rejectsDifferentDimensionsEvenForTheSameNumberOfPixels() {
        var selected = select(image(3, 4, 0), new RegionSelection(0, 0, 2, 2));
        var swapped = image(4, 3, 0);
        assertEquals("CANDIDATE_SIZE_MISMATCH", assertThrows(ApiException.class, () -> selected.composite(swapped)).code());
        assertThrows(ApiException.class, () -> selected.verify(swapped));
    }

    @Test
    void replacementIsCenteredAndUprightOnRotatedCanvas() {
        var source = image(3, 3, 0x00ABCDEF);
        var layer = original.transformed(2, 0, 90, 2, 1);
        var selected = RegionRaster.select(canvas(2, 6, layer), layer, source, new RegionSelection(0, 0, 2, 4));
        var replacement = image(4, 4, 0xFFAAAAAA);
        for (int y = 0; y < 4; y++) {
            replacement.setRGB(1, y, y < 2 ? 0xFFFF0000 : 0xFF00FF00);
            replacement.setRGB(2, y, y < 2 ? 0xFF0000FF : 0xFF111111);
        }
        var result = selected.replace(replacement);
        selected.verify(result);
        assertArrayEquals(new int[]{0xFF0000FF, 0xFF111111, 0xFFFF0000, 0xFF00FF00},
                result.getRGB(0, 0, 2, 2, null, 0, 2));
        assertEquals(0x00ABCDEF, result.getRGB(2, 0));
        assertEquals(0x00ABCDEF, source.getRGB(0, 0));
    }

    @Test
    void replacementFillsTheFirstRotatedPixelAtTheExactTopLeftBoundary() {
        var source = image(12, 12, 0);
        double rad = -179 * Math.PI / 180;
        var layer = original.transformed(6 - Math.cos(rad) * 5.5 + Math.sin(rad) * 5.5,
                6 - Math.sin(rad) * 5.5 - Math.cos(rad) * 5.5, -179, 1, 1);
        var selected = RegionRaster.select(canvas(12, 12, layer), layer, source, new RegionSelection(6, 6, 4, 4));
        var replacement = image(12, 12, 0xff123456);
        assertEquals(0xff123456, selected.composite(replacement).getRGB(5, 5));
        assertEquals(0xff123456, selected.replace(replacement).getRGB(5, 5));
    }

    @Test
    void eraseInterpolatesTheSurroundingBackgroundIncludingAlpha() {
        var source = image(3, 1, 0xFF0000FF);
        source.setRGB(0, 0, 0x00FF0000);
        source.setRGB(1, 0, 0xFF00FF00);
        var selected = select(source, new RegionSelection(1, 0, 1, 1));
        var erased = selected.erase();
        selected.verify(erased);
        assertEquals(0x800000FF, erased.getRGB(1, 0));
        assertEquals(0xFF00FF00, source.getRGB(1, 0));
        var edge = select(source, new RegionSelection(0, 0, 2, 1));
        assertEquals(0xFF0000FF, edge.erase().getRGB(0, 0));
        var all = select(source, new RegionSelection(0, 0, 3, 1));
        assertEquals("NO_ERASE_BACKGROUND", assertThrows(ApiException.class, all::erase).code());
    }

    @Test
    void eraseBorrowsFromCornersWhenAnAngledSelectionCoversTheEntireMiddleRowAndColumn() {
        var source = image(5, 5, 0xFF00FF00);
        for (int x : List.of(0, 4)) {
            for (int y : List.of(0, 4)) source.setRGB(x, y, 0x80123456);
        }
        var layer = original.transformed(5.5, 5.5 - Math.sqrt(2) * 2.5, 45, 1, 1);
        var selected = RegionRaster.select(canvas(10, 10, layer), layer, source, new RegionSelection(3, 3, 5, 5));
        assertEquals(21, selected.selectedPixels());
        var erased = selected.erase();
        selected.verify(erased);
        assertEquals(0x80123456, erased.getRGB(2, 2));
    }

    private static BufferedImage image(int width, int height, int rgba) {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) image.setRGB(x, y, rgba);
        }
        return image;
    }
}
