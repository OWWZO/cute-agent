package org.wwz.ai.infrastructure.hotspot.content;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.domain.hotspot.content.XArticleFetchPort.XArticle;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 把 SocialData 返回的 X Article（DraftJS blocks）还原为正文文本与页面 HTML。
 */
public final class XArticleParser {

    private static final Map<String, String> STYLE_TAGS = Map.of(
            "Bold", "strong", "Italic", "em", "Strikethrough", "del");
    private static final Map<String, String> HEADING_TAGS = Map.of(
            "header-one", "h2", "header-two", "h3", "header-three", "h4");
    private static final Map<String, String> TEXT_MARKS = Map.of(
            "header-one", "# ", "header-two", "## ", "header-three", "### ",
            "blockquote", "> ", "unordered-list-item", "- ", "ordered-list-item", "1. ");

    private XArticleParser() {
    }

    public static Optional<XArticle> parse(JSONObject article) {
        if (article == null) {
            return Optional.empty();
        }
        JSONObject state = article.getJSONObject("content_state");
        JSONArray blocks = state == null ? null : state.getJSONArray("blocks");
        List<String> lines = new ArrayList<>();
        if (blocks != null) {
            for (Object raw : blocks) {
                if (!(raw instanceof JSONObject block)) {
                    continue;
                }
                String text = block.getString("text");
                String type = block.getString("type");
                if (text == null || text.trim().isEmpty() || "atomic".equals(type)) {
                    continue;
                }
                String mark = TEXT_MARKS.getOrDefault(type == null ? "" : type, "");
                lines.add(mark + text.trim());
            }
        }
        String text = String.join("\n\n", lines).trim();
        if (text.isEmpty()) {
            return Optional.empty();
        }
        String title = article.getString("title");
        return Optional.of(new XArticle(
                title == null ? "" : title.trim(),
                text,
                html(article, blocks)));
    }

    private static String html(JSONObject article, JSONArray blocks) {
        Map<String, JSONObject> entities = entities(article);
        Map<String, JSONObject> media = media(article);
        String postUrl = "https://x.com/i/status/" + article.getString("postTweetId");
        String original = escape(postUrl);
        List<String> parts = new ArrayList<>();
        String cover = article.getString("cover_url");
        if (cover != null && !cover.isBlank()) {
            parts.add("<figure><img src=\"" + escape(cover) + "\" alt=\"\"></figure>");
        }
        if (blocks != null) {
            for (int i = 0; i < blocks.size(); i++) {
                Object rawBlock = blocks.get(i);
                if (!(rawBlock instanceof JSONObject block)) {
                    continue;
                }
                String type = block.getString("type");
                if (type == null) {
                    type = "unstyled";
                }
                if ("unordered-list-item".equals(type) || "ordered-list-item".equals(type)) {
                    List<String> items = new ArrayList<>();
                    while (i < blocks.size() && blocks.get(i) instanceof JSONObject next
                            && type.equals(next.getString("type"))) {
                        String text = next.getString("text");
                        if (text != null && !text.trim().isEmpty()) {
                            items.add("<li>" + inline(next, entities) + "</li>");
                        }
                        i++;
                    }
                    i--;
                    if (!items.isEmpty()) {
                        String tag = "ordered-list-item".equals(type) ? "ol" : "ul";
                        parts.add("<" + tag + ">" + String.join("", items) + "</" + tag + ">");
                    }
                } else if ("atomic".equals(type)) {
                    parts.addAll(atomic(block, entities, media, original));
                } else {
                    String text = block.getString("text");
                    if (text == null || text.trim().isEmpty()) {
                        continue;
                    }
                    String words = inline(block, entities);
                    String heading = HEADING_TAGS.get(type);
                    if (heading != null) {
                        parts.add("<" + heading + ">" + words + "</" + heading + ">");
                    } else if ("blockquote".equals(type)) {
                        parts.add("<blockquote><p>" + words + "</p></blockquote>");
                    } else {
                        parts.add("<p>" + words + "</p>");
                    }
                }
            }
        }
        String html = HtmlSanitizer.sanitize(String.join("", parts), postUrl);
        return html.isBlank() ? null : html;
    }

    private static List<String> atomic(JSONObject block, Map<String, JSONObject> entities,
                                       Map<String, JSONObject> media, String original) {
        List<String> parts = new ArrayList<>();
        JSONArray ranges = block.getJSONArray("entityRanges");
        if (ranges == null) {
            return parts;
        }
        for (Object rawRange : ranges) {
            if (!(rawRange instanceof JSONObject range)) {
                continue;
            }
            JSONObject entity = entities.get(String.valueOf(range.get("key")));
            if (entity == null) {
                continue;
            }
            String entityType = entity.getString("type");
            JSONObject data = entity.getJSONObject("data");
            if ("MEDIA".equals(entityType) && data != null) {
                JSONArray items = data.getJSONArray("mediaItems");
                if (items == null) {
                    continue;
                }
                for (Object rawItem : items) {
                    if (!(rawItem instanceof JSONObject item)) {
                        continue;
                    }
                    JSONObject info = media.get(String.valueOf(item.get("mediaId")));
                    if (info == null) {
                        continue;
                    }
                    String imageUrl = info.getString("original_img_url");
                    if (imageUrl != null && !imageUrl.isBlank()) {
                        parts.add("<figure><img src=\"" + escape(imageUrl) + "\""
                                + size(info) + " alt=\"\"></figure>");
                        continue;
                    }
                    JSONObject preview = info.getJSONObject("preview_image");
                    String previewUrl = preview == null ? null : preview.getString("original_img_url");
                    String videoUrl = pickVideo(info.getJSONArray("variants"));
                    String poster = previewUrl == null || previewUrl.isBlank()
                            ? "" : " poster=\"" + escape(previewUrl) + "\"";
                    String label = "在 X 查看原视频";
                    if (videoUrl != null) {
                        parts.add("<figure><video src=\"" + escape(videoUrl) + "\"" + poster
                                + size(preview) + "></video><a href=\"" + original + "\">"
                                + label + "</a></figure>");
                    } else if (previewUrl != null && !previewUrl.isBlank()) {
                        parts.add("<figure><a href=\"" + original + "\"><img src=\""
                                + escape(previewUrl) + "\"" + size(preview) + " alt=\"\"></a></figure>");
                    }
                }
            } else if ("DIVIDER".equals(entityType)) {
                parts.add("<hr>");
            } else if ("TWEET".equals(entityType) && data != null) {
                String tweetId = data.getString("tweetId");
                if (tweetId != null && tweetId.matches("\\d+")) {
                    String url = "https://x.com/i/status/" + tweetId;
                    parts.add("<p><a href=\"" + url + "\">" + url + "</a></p>");
                }
            } else if ("MARKDOWN".equals(entityType) && data != null) {
                String markdown = data.getString("markdown");
                if (markdown != null && !markdown.isBlank()) {
                    parts.add(MarkdownToHtml.render(markdown));
                }
            }
        }
        return parts;
    }

    private static String pickVideo(JSONArray variants) {
        if (variants == null) {
            return null;
        }
        String best = null;
        long bestRate = Long.MAX_VALUE;
        for (Object raw : variants) {
            if (!(raw instanceof JSONObject variant)) {
                continue;
            }
            String url = variant.getString("url");
            String contentType = variant.getString("content_type");
            if (url == null || !"video/mp4".equals(contentType)) {
                continue;
            }
            long bitRate = variant.getLongValue("bit_rate");
            if (bitRate <= 832_000L && bitRate < bestRate) {
                best = url;
                bestRate = bitRate;
            }
            if (best == null) {
                best = url;
                bestRate = bitRate;
            }
        }
        return best;
    }

    private static String size(JSONObject image) {
        if (image == null) {
            return "";
        }
        int width = image.getIntValue("original_img_width");
        int height = image.getIntValue("original_img_height");
        return width > 0 && height > 0 ? " width=\"" + width + "\" height=\"" + height + "\"" : "";
    }

    private static String inline(JSONObject block, Map<String, JSONObject> entities) {
        String text = block.getString("text");
        if (text == null || text.isEmpty()) {
            return "";
        }
        int[] chars = text.codePoints().toArray();
        List<List<String>> tags = new ArrayList<>(chars.length);
        String[] hrefs = new String[chars.length];
        for (int i = 0; i < chars.length; i++) {
            tags.add(new ArrayList<>());
        }
        JSONArray styleRanges = block.getJSONArray("inlineStyleRanges");
        if (styleRanges != null) {
            for (Object raw : styleRanges) {
                if (!(raw instanceof JSONObject range)) {
                    continue;
                }
                String tag = STYLE_TAGS.get(range.getString("style"));
                if (tag == null) {
                    continue;
                }
                int from = Math.max(0, range.getIntValue("offset"));
                int to = Math.min(chars.length, from + range.getIntValue("length"));
                for (int i = from; i < to; i++) {
                    if (!tags.get(i).contains(tag)) {
                        tags.get(i).add(tag);
                    }
                }
            }
        }
        JSONArray entityRanges = block.getJSONArray("entityRanges");
        if (entityRanges != null) {
            for (Object raw : entityRanges) {
                if (!(raw instanceof JSONObject range)) {
                    continue;
                }
                JSONObject entity = entities.get(String.valueOf(range.get("key")));
                JSONObject data = entity == null ? null : entity.getJSONObject("data");
                String url = entity != null && "LINK".equals(entity.getString("type")) && data != null
                        ? data.getString("url") : null;
                if (url == null || !url.matches("(?i)^https?://.*")) {
                    continue;
                }
                int from = Math.max(0, range.getIntValue("offset"));
                int to = Math.min(chars.length, from + range.getIntValue("length"));
                for (int i = from; i < to; i++) {
                    hrefs[i] = url;
                }
            }
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < chars.length; ) {
            int j = i + 1;
            while (j < chars.length && java.util.Objects.equals(hrefs[j], hrefs[i])) {
                j++;
            }
            String inner = styled(chars, tags, i, j);
            if (hrefs[i] != null) {
                out.append("<a href=\"").append(escape(hrefs[i])).append("\">").append(inner).append("</a>");
            } else {
                out.append(inner);
            }
            i = j;
        }
        return out.toString();
    }

    private static String styled(int[] chars, List<List<String>> tags, int from, int to) {
        StringBuilder out = new StringBuilder();
        for (int i = from; i < to; ) {
            List<String> key = new ArrayList<>(tags.get(i));
            key.sort(String::compareTo);
            int j = i + 1;
            while (j < to) {
                List<String> next = new ArrayList<>(tags.get(j));
                next.sort(String::compareTo);
                if (!next.equals(key)) {
                    break;
                }
                j++;
            }
            StringBuilder text = new StringBuilder();
            for (int k = i; k < j; k++) {
                if (chars[k] == '\n') {
                    text.append("<br>");
                } else {
                    text.append(escape(new String(Character.toChars(chars[k]))));
                }
            }
            String segment = text.toString();
            for (String tag : List.of("del", "em", "strong")) {
                if (key.contains(tag)) {
                    segment = "<" + tag + ">" + segment + "</" + tag + ">";
                }
            }
            out.append(segment);
            i = j;
        }
        return out.toString();
    }

    private static Map<String, JSONObject> entities(JSONObject article) {
        Map<String, JSONObject> out = new LinkedHashMap<>();
        JSONObject state = article.getJSONObject("content_state");
        if (state == null) {
            return out;
        }
        Object map = state.get("entityMap");
        if (map instanceof JSONArray array) {
            for (Object raw : array) {
                if (raw instanceof JSONObject entry) {
                    JSONObject value = entry.getJSONObject("value");
                    if (value != null) {
                        out.put(String.valueOf(entry.get("key")), value);
                    }
                }
            }
        } else if (map instanceof JSONObject object) {
            for (String key : object.keySet()) {
                Object value = object.get(key);
                if (value instanceof JSONObject entry) {
                    out.put(key, entry);
                }
            }
        }
        return out;
    }

    private static Map<String, JSONObject> media(JSONObject article) {
        Map<String, JSONObject> out = new LinkedHashMap<>();
        JSONArray entities = article.getJSONArray("media_entities");
        if (entities == null) {
            return out;
        }
        for (Object raw : entities) {
            if (raw instanceof JSONObject entity) {
                JSONObject info = entity.getJSONObject("media_info");
                if (info != null) {
                    out.put(String.valueOf(entity.get("media_id")), info);
                }
            }
        }
        return out;
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
