package org.wwz.ai.infrastructure.imagegeneration;

import org.junit.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * 参考图自动压缩：大图长边压到 1024 转 JPEG，小图原样，蒙版跟随源图尺寸保 alpha。
 * 背景是 Magpie/Luna 上游对多张大体积参考图会断连接（502），见客户端压缩处注释。
 */
public class ImageGenerationClientCompressionTest {

    @Test
    public void compressesLargeReferenceToJpegWithinMaxEdge() throws Exception {
        ImageGenerationClient.LoadedImage large = loadedImage("ref.png", noisyPng(2048, 1536));
        ImageGenerationClient.LoadedImage compressed =
                ImageGenerationClient.compressReferenceImage(large);

        assertEquals("image/jpeg", compressed.getMimeType());
        assertEquals("ref.jpg", compressed.getFileName());
        assertTrue(compressed.getBytes().length < large.getBytes().length);
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(compressed.getBytes()));
        assertEquals(ImageGenerationClient.REFERENCE_MAX_EDGE,
                Math.max(decoded.getWidth(), decoded.getHeight()));
    }

    @Test
    public void keepsSmallReferenceUntouched() throws Exception {
        ImageGenerationClient.LoadedImage small = loadedImage("small.png", solidPng(256, 256));
        assertSame(small, ImageGenerationClient.compressReferenceImage(small));
    }

    @Test
    public void keepsUndecodableReferenceUntouched() {
        ImageGenerationClient.LoadedImage broken =
                loadedImage("broken.webp", new byte[]{1, 2, 3, 4});
        assertSame(broken, ImageGenerationClient.compressReferenceImage(broken));
    }

    @Test
    public void resizesMaskToCompressedSourceKeepingAlpha() throws Exception {
        ImageGenerationClient.LoadedImage source = loadedImage("source.jpg", solidPng(1024, 768));
        BufferedImage maskImage = new BufferedImage(2048, 1536, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = maskImage.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, 2048, 1536);
        graphics.setComposite(java.awt.AlphaComposite.Clear);
        graphics.fillOval(700, 500, 600, 600);
        graphics.dispose();
        ImageGenerationClient.LoadedImage mask = loadedImage("mask.png", png(maskImage));

        ImageGenerationClient.LoadedImage resized =
                ImageGenerationClient.resizeMaskTo(mask, source);

        assertEquals("image/png", resized.getMimeType());
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(resized.getBytes()));
        assertEquals(1024, decoded.getWidth());
        assertEquals(768, decoded.getHeight());
        int centerAlpha = (decoded.getRGB(512, 384) >>> 24) & 0xFF;
        assertTrue("mask center should stay transparent, alpha=" + centerAlpha, centerAlpha < 128);
    }

    private static ImageGenerationClient.LoadedImage loadedImage(String name, byte[] bytes) {
        return new ImageGenerationClient.LoadedImage(name, "image/png", bytes);
    }

    private static byte[] noisyPng(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(42L);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, random.nextInt(0xFFFFFF));
            }
        }
        return png(image);
    }

    private static byte[] solidPng(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.YELLOW);
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        return png(image);
    }

    private static byte[] png(BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
