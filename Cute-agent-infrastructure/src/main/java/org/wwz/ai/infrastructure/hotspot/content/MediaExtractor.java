package org.wwz.ai.infrastructure.hotspot.content;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.wwz.ai.domain.hotspot.content.MediaItem;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MediaExtractor {

    private MediaExtractor() {
    }

    public static List<MediaItem> extract(Document document, String baseUrl) {
        Map<String, MediaItem> out = new LinkedHashMap<>();
        Elements images = document.select("article img, main img, img");
        for (Element image : images) {
            String url = firstNonBlank(image.attr("data-src"), image.attr("data-original"),
                    widestCandidate(image.attr("data-srcset")), widestCandidate(image.attr("srcset")),
                    image.attr("src"));
            url = absolute(url, baseUrl);
            if (url == null || url.startsWith("data:") || url.startsWith("blob:")) {
                continue;
            }
            out.putIfAbsent(url, MediaItem.builder()
                    .kind("image")
                    .url(url)
                    .width(parseInt(image.attr("width")))
                    .height(parseInt(image.attr("height")))
                    .alt(image.attr("alt").isBlank() ? null : image.attr("alt"))
                    .build());
            if (out.size() >= 20) {
                break;
            }
        }
        for (Element video : document.select("video")) {
            String poster = absolute(video.attr("poster"), baseUrl);
            String src = absolute(firstNonBlank(video.attr("src"), video.attr("data-src")), baseUrl);
            if (src == null) {
                Element source = video.selectFirst("source[src]");
                src = source == null ? null : absolute(source.attr("src"), baseUrl);
            }
            if (src == null) {
                continue;
            }
            out.putIfAbsent(src, MediaItem.builder()
                    .kind("video")
                    .url(src)
                    .poster(poster)
                    .width(parseInt(video.attr("width")))
                    .height(parseInt(video.attr("height")))
                    .build());
        }
        return List.copyOf(out.values());
    }

    public static MediaItem cover(List<MediaItem> media) {
        if (media == null) {
            return null;
        }
        for (MediaItem item : media) {
            if ("image".equals(item.getKind())) {
                return item;
            }
        }
        return media.isEmpty() ? null : media.get(0);
    }

    public static String absolute(String raw, String base) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            if (base == null || base.isBlank()) {
                return raw.trim();
            }
            return java.net.URI.create(base).resolve(raw.trim()).toString();
        } catch (RuntimeException e) {
            return raw.trim();
        }
    }

    private static String widestCandidate(String srcset) {
        if (srcset == null || srcset.isBlank()) {
            return "";
        }
        String best = "";
        double bestSize = -1;
        for (String entry : srcset.split(",")) {
            String[] parts = entry.trim().split("\\s+");
            if (parts.length == 0 || parts[0].isBlank()) {
                continue;
            }
            double size = 1;
            if (parts.length > 1) {
                String descriptor = parts[1].toLowerCase();
                try {
                    size = Double.parseDouble(descriptor.replaceAll("[wx]$", ""));
                } catch (NumberFormatException ignored) {
                    size = 1;
                }
            }
            if (size > bestSize) {
                bestSize = size;
                best = parts[0];
            }
        }
        return best;
    }

    private static Integer parseInt(String value) {
        try {
            return value == null || value.isBlank() ? null : Integer.parseInt(value.replace("px", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }
}
