package com.yuli.yulight.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class AssetImageCodecTest {

    @Test
    void detectsTheImageFormatFromTheBytes() throws Exception {
        var image = new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "JPEG", bytes);

        var decoded = AssetImageCodec.decode(bytes.toByteArray());

        assertEquals("image/jpeg", decoded.contentType());
        assertEquals(2, decoded.image().getWidth());
        assertEquals(3, decoded.image().getHeight());
    }

    @Test
    void rejectsNonImageData() {
        assertThrows(IllegalArgumentException.class, () -> AssetImageCodec.decode(new byte[]{1, 2, 3}));
    }

    @Test
    void rejectsImageFormatsOutsideTheUploadContract() throws Exception {
        var image = new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "GIF", bytes);

        assertThrows(IllegalArgumentException.class, () -> AssetImageCodec.decode(bytes.toByteArray()));
    }

    @Test
    void decodesRotatedJpegInTheSameOrientationAsTheBrowser() throws Exception {
        var source = new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB);
        var raw = new ByteArrayOutputStream();
        ImageIO.write(source, "JPEG", raw);

        var exif = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        exif.put(new byte[]{'E', 'x', 'i', 'f', 0, 0});
        exif.putShort((short) 0x4949).putShort((short) 42).putInt(8);
        exif.putShort((short) 1).putShort((short) 0x0112).putShort((short) 3).putInt(1);
        exif.putShort((short) 6).putShort((short) 0).putInt(0);
        var jpeg = new ByteArrayOutputStream();
        byte[] encoded = raw.toByteArray();
        jpeg.write(encoded, 0, 2);
        jpeg.write(new byte[]{(byte) 0xff, (byte) 0xe1, 0, 34});
        jpeg.write(exif.array());
        jpeg.write(encoded, 2, encoded.length - 2);

        var image = AssetImageCodec.decode(jpeg.toByteArray()).image();

        assertEquals(3, image.getWidth());
        assertEquals(2, image.getHeight());
    }
}
