package org.wwz.ai.infrastructure.hotspot.media;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.publication.HotspotOgRendererPort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class OgImageRenderer implements HotspotOgRendererPort {

    private static final long MAX_MEMORY_BYTES = 32L * 1024 * 1024;
    private static final int MAX_MEMORY_IMAGES = 400;
    private static final int RENDER_CONCURRENCY = 3;

    private final Path cacheDir;
    private final int ttlDays;
    private final Semaphore renderSlots = new Semaphore(RENDER_CONCURRENCY);
    private final Map<String, Cached> memory = new LinkedHashMap<>(64, 0.75f, true);
    private long memoryBytes;

    public OgImageRenderer(HotspotProperties properties) {
        this.cacheDir = Path.of(properties.getMedia().getCacheDir() == null
                ? "./runtime/hotspot/media" : properties.getMedia().getCacheDir()).resolve("og");
        this.ttlDays = Math.max(1, properties.getMedia().getTtlDays());
    }

    @Override
    public OgImage render(OgRenderRequest request) {
        String key = sha256(request.cacheKey() + "|" + request.width() + "x" + request.height());
        synchronized (this) {
            Cached hit = memory.get(key);
            if (hit != null) {
                return new OgImage(hit.png(), hit.etag());
            }
        }
        byte[] disk = readDisk(key);
        if (disk != null) {
            OgImage image = new OgImage(disk, "\"" + sha256Bytes(disk) + "\"");
            remember(key, image);
            return image;
        }
        renderSlots.acquireUninterruptibly();
        try {
            byte[] png = draw(request);
            OgImage image = new OgImage(png, "\"" + sha256Bytes(png) + "\"");
            remember(key, image);
            writeDisk(key, png);
            return image;
        } catch (IOException e) {
            throw new IllegalStateException("failed to render share image", e);
        } finally {
            renderSlots.release();
        }
    }

    private byte[] draw(OgRenderRequest request) throws IOException {
        int width = request.width();
        int height = request.height();
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setPaint(new GradientPaint(0, 0, new Color(18, 25, 48),
                    width, height, new Color(36, 87, 120)));
            graphics.fillRect(0, 0, width, height);
            graphics.setColor(new Color(255, 255, 255, 36));
            graphics.fillOval(width - 360, -180, 520, 520);
            graphics.fillOval(-120, height - 220, 380, 380);

            int pad = Math.round(width * 0.065f);
            graphics.setColor(new Color(147, 197, 253));
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(22, width / 42)));
            graphics.drawString(defaultText(request.siteName(), "AI热点"), pad, pad + 42);

            graphics.setColor(Color.WHITE);
            int titleSize = Math.max(38, width / 20);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, titleSize));
            FontMetrics titleMetrics = graphics.getFontMetrics();
            int titleTop = pad + 105;
            for (String line : wrap(defaultText(request.title(), "AI热点"), titleMetrics,
                    width - pad * 2, 3)) {
                graphics.drawString(line, pad, titleTop);
                titleTop += titleMetrics.getHeight() + 12;
            }

            String subtitle = defaultText(request.subtitle(), "");
            if (!subtitle.isBlank()) {
                graphics.setColor(new Color(191, 219, 254));
                graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(24, width / 36)));
                graphics.drawString(subtitle, pad, Math.min(height - pad - 150, titleTop + 34));
            }

            String summary = defaultText(request.summary(), "");
            if (!summary.isBlank()) {
                graphics.setColor(new Color(226, 232, 240));
                graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(22, width / 44)));
                FontMetrics bodyMetrics = graphics.getFontMetrics();
                int y = Math.min(height - pad - 46, titleTop + 112);
                for (String line : wrap(summary, bodyMetrics, width - pad * 2, 3)) {
                    graphics.drawString(line, pad, y);
                    y += bodyMetrics.getHeight() + 10;
                }
            }
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static List<String> wrap(String text, FontMetrics metrics, int maxWidth, int maxLines) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return lines;
        }
        StringBuilder line = new StringBuilder();
        for (int offset = 0; offset < text.length(); offset++) {
            char ch = text.charAt(offset);
            if (ch == '\n' || metrics.stringWidth(line.toString() + ch) > maxWidth) {
                if (!line.isEmpty()) {
                    lines.add(line.toString());
                    line.setLength(0);
                    if (lines.size() >= maxLines) {
                        return lines;
                    }
                }
                if (ch == '\n') {
                    continue;
                }
            }
            line.append(ch);
        }
        if (!line.isEmpty() && lines.size() < maxLines) {
            lines.add(line.toString());
        }
        return lines;
    }

    private synchronized void remember(String key, OgImage image) {
        Cached old = memory.put(key, new Cached(image.png(), image.etag()));
        memoryBytes += image.png().length;
        if (old != null) {
            memoryBytes -= old.png().length;
        }
        var iterator = memory.entrySet().iterator();
        while ((memory.size() > MAX_MEMORY_IMAGES || memoryBytes > MAX_MEMORY_BYTES)
                && iterator.hasNext()) {
            var entry = iterator.next();
            memoryBytes -= entry.getValue().png().length;
            iterator.remove();
        }
    }

    private byte[] readDisk(String key) {
        try {
            Path file = cacheDir.resolve(key + ".png");
            if (!Files.isRegularFile(file)) {
                return null;
            }
            Instant modified = Files.getLastModifiedTime(file).toInstant();
            if (!modified.plus(Duration.ofDays(ttlDays)).isAfter(Instant.now())) {
                Files.deleteIfExists(file);
                return null;
            }
            return Files.readAllBytes(file);
        } catch (IOException e) {
            return null;
        }
    }

    private void writeDisk(String key, byte[] png) {
        try {
            Files.createDirectories(cacheDir);
            Files.write(cacheDir.resolve(key + ".png"), png);
        } catch (IOException ignored) {
            // OG disk cache is best effort
        }
    }

    private static String defaultText(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String sha256(String value) {
        return sha256Bytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Bytes(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record Cached(byte[] png, String etag) {
    }
}
