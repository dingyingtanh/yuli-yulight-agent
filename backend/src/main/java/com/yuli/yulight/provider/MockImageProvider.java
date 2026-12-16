package com.yuli.yulight.provider;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** 用固定种子的 Java2D 图像支持无外部密钥的编辑流程。 */
@Component
@ConditionalOnProperty(name = "yulight.provider.type", havingValue = "mock")
public final class MockImageProvider implements ImageProvider {

    /** 使用固定标识区分本地演示图和云模型结果。 */
    @Override
    public String modelName() {
        return "mock";
    }

    @Override
    public boolean safeToRepeatSubmission() {
        return true;
    }

    private static final int IMAGE_SIZE = 768;

    @Override
    public GenerationResult submit(String prompt, int count) {
        if (prompt == null || prompt.isBlank() || count < 1 || count > 4) {
            throw new IllegalArgumentException("请提供提示词并生成 1 至 4 张图片");
        }
        List<byte[]> images = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            images.add(render(prompt.hashCode() * 31L + index * 4099L));
        }
        return new GenerationResult(null, images);
    }

    @Override
    public GenerationResult poll(String ticket) {
        throw new ProviderException("模拟生图直接返回图片，没有异步任务", false);
    }

    private static byte[] render(long seed) {
        Random random = new Random(seed);
        float hue = random.nextFloat();
        BufferedImage image = new BufferedImage(IMAGE_SIZE, IMAGE_SIZE, BufferedImage.TYPE_INT_RGB);
        Graphics2D canvas = image.createGraphics();
        try {
            canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            fillGradient(canvas, color(hue, 0.43f, 0.32f), color(hue + 0.12f, 0.33f, 0.94f), 0, IMAGE_SIZE);
            int sunX = 116 + random.nextInt(480);
            int sunY = 104 + random.nextInt(190);
            canvas.setColor(color(hue + 0.18f, 0.25f, 1f));
            canvas.fillOval(sunX, sunY, 102, 102);
            mountain(canvas, color(hue + 0.05f, 0.31f, 0.60f), 410, 140, random);
            mountain(canvas, color(hue, 0.42f, 0.47f), 483, 115, random);
            mountain(canvas, color(hue + 0.04f, 0.54f, 0.32f), 571, 88, random);
            fillGradient(canvas, color(hue, 0.59f, 0.26f), color(hue + 0.17f, 0.37f, 0.59f), 602, IMAGE_SIZE);
            highlights(canvas, sunX + 51, hue + 0.16f, random);
        } finally {
            canvas.dispose();
        }
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        } catch (IOException exception) {
            throw new ProviderException("无法生成模拟图像", false);
        }
    }

    private static Color color(float hue, float saturation, float brightness) {
        return Color.getHSBColor(hue % 1f, saturation, brightness);
    }

    private static void fillGradient(Graphics2D canvas, Color top, Color bottom, int from, int to) {
        canvas.setPaint(new GradientPaint(0, from, top, 0, to, bottom));
        canvas.fillRect(0, from, IMAGE_SIZE, to - from);
    }

    private static void mountain(Graphics2D canvas, Color color, int baseline, int height, Random random) {
        Path2D path = new Path2D.Double();
        path.moveTo(0, baseline);
        for (int x = 0; x <= IMAGE_SIZE; x += 24) {
            double ridge = Math.sin(x / 118.0) * height / 3.0 + Math.cos(x / 49.0) * height / 6.0;
            path.lineTo(x, baseline - height / 3.0 - ridge - random.nextInt(25));
        }
        path.lineTo(IMAGE_SIZE, IMAGE_SIZE);
        path.lineTo(0, IMAGE_SIZE);
        path.closePath();
        canvas.setColor(color);
        canvas.fill(path);
    }

    private static void highlights(Graphics2D canvas, int center, float hue, Random random) {
        Color highlight = color(hue, 0.20f, 0.98f);
        for (int index = 0; index < 48; index++) {
            int y = 612 + random.nextInt(IMAGE_SIZE - 612);
            int width = 4 + random.nextInt(36);
            int x = center - 77 + random.nextInt(154);
            canvas.setColor(new Color(highlight.getRed(), highlight.getGreen(), highlight.getBlue(), 12 + random.nextInt(55)));
            canvas.drawLine(x, y, x + width, y);
        }
    }
}
