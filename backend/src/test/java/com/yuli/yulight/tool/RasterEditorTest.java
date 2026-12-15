package com.yuli.yulight.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;

class RasterEditorTest {

    @Test
    void cropKeepsOnlyTheRequestedPixels() {
        var image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(1, 0, 0xff241c54);
        image.setRGB(2, 1, 0x80341a09);

        var result = RasterEditor.crop(image, 1, 0, 2, 2);

        assertEquals(2, result.getWidth());
        assertEquals(2, result.getHeight());
        assertEquals(0xff241c54, result.getRGB(0, 0));
        assertEquals(0x80341a09, result.getRGB(1, 1));
    }

    @Test
    void cropRejectsAnOutOfBoundsRectangle() {
        var image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_ARGB);

        assertThrows(IllegalArgumentException.class, () -> RasterEditor.crop(image, 2, 1, 2, 1));
    }

    @Test
    void completelyDesaturatingAPixelPreservesItsAlpha() {
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0x80402000);

        var result = RasterEditor.adjust(image, 0, -100);

        assertEquals(0x80242424, result.getRGB(0, 0));
    }

    @Test
    void brightnessClampsChannelsWithoutChangingAlpha() {
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0x803380ff);

        var result = RasterEditor.adjust(image, 100, 0);

        assertEquals(0x80ffffff, result.getRGB(0, 0));
    }
}
