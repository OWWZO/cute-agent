package org.wwz.ai.application.hotspot.publication;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 公开条目的展示派生：X 帖视图、仅摘要/隐藏原文规则、剥离未核实图片。
 */
public final class HotspotPublicViews {

    private static final Pattern PARAGRAPH_BREAK = Pattern.compile(
            "\\n(?:[ \\t\\u00A0\\u3000]*\\n)+");
    private static final Pattern LIST_ITEM = Pattern.compile(
            "^[ \\t]*(?:[-*+•·▪◦●➤][ \\t]+|(\\d{1,3})(?:[.)][ \\t]+|、[ \\t]*))(?=\\S)");
    private static final Pattern QUOTE_LINE = Pattern.compile("^[ \\t]*>[ \\t]?");
    private static final Pattern HEADING_LINE = Pattern.compile("^(#{1,6})[ \\t]+(.+)$");
    private static final Pattern INLINE = Pattern.compile(
            "(`[^`\\n]+`|\\*\\*[^*\\n]+\\*\\*|\\[[^\\]\\n]+\\]\\(https?://[^)\\s]+\\))");
    private static final Pattern LINK = Pattern.compile(
            "^\\[([^\\]\\n]+)\\]\\((https?://[^)\\s]+)\\)$");
    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"']+");

    private HotspotPublicViews() {
    }

    /**
     * X 帖正文和媒体只在来源允许全文展示、且未隐藏原文时对外显示。
     */
    public static boolean showsPost(PublicItem item) {
        return "x".equals(item.getChannel()) && !item.isSuppressOriginal()
                && "full".equals(item.getBodyMode());
    }

    public static boolean markdownAvailable(PublicItem item) {
        if (!"public".equals(item.getVisibility()) || !"editorial".equals(item.getParticipationMode())) {
            return false;
        }
        if (item.getSummary() != null && !item.getSummary().isBlank()) {
            return true;
        }
        if (showsPost(item) && hasPostContent(item)) {
            return true;
        }
        return "full".equals(item.getBodyMode()) && item.getBodyHtml() != null
                && !item.getBodyHtml().isBlank();
    }

    public static boolean hasPostContent(PublicItem item) {
        JSONObject post = HotspotJson.object(item.getXPost());
        if (post == null) {
            return false;
        }
        if (text(post.getString("text")) != null) {
            return true;
        }
        JSONArray media = post.getJSONArray("media");
        if (media != null && !media.isEmpty()) {
            return true;
        }
        JSONObject quoted = post.getJSONObject("quoted");
        return quoted != null && text(quoted.getString("text")) != null;
    }

    public static Map<String, Object> xView(PublicItem item, String translation,
                                            String quotedTranslation,
                                            HotspotProperties properties, Instant now,
                                            boolean compact, boolean responsive) {
        if (!showsPost(item) || item.getXPost() == null) {
            return null;
        }
        JSONObject rawPost = HotspotJson.object(item.getXPost());
        if (rawPost == null) {
            return null;
        }
        JSONObject post = withXArticle(rawPost, HotspotJson.object(item.getXArticle()));
        String text = post.getString("text");
        JSONObject article = HotspotJson.object(item.getXArticle());
        boolean hasArticle = article != null && text(article.getString("text")) != null;
        Map<String, Object> view = new LinkedHashMap<>();
        String handle = post.getString("handle");
        view.put("authorName", text(post.getString("authorName")) != null
                ? post.getString("authorName") : (handle == null ? "" : handle));
        view.put("handle", handle == null ? "" : handle);
        String avatar = item.getAuthorAvatarUrl() != null
                ? item.getAuthorAvatarUrl() : post.getString("avatarUrl");
        view.put("avatarUrl", HotspotMediaUrls.proxied(avatar, "avatar", properties, now));
        if (responsive) {
            String avatarSrcSet = HotspotMediaUrls.srcSet(avatar, "avatar", properties, now);
            if (avatarSrcSet != null) {
                view.put("avatarSrcSet", avatarSrcSet);
            }
        }
        view.put("text", text == null ? "" : text);
        view.put("article", hasArticle);
        view.put("translation", !hasArticle && text(translation) != null
                && text != null && !translation.trim().equals(text.trim())
                && !isEmptyOrLinkOnly(text) ? translation : null);
        JSONObject quoted = post.getJSONObject("quoted");
        if (quoted != null) {
            String quotedText = quoted.getString("text");
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("authorName", quoted.getString("authorName") == null ? "" : quoted.getString("authorName"));
            q.put("handle", quoted.getString("handle") == null ? "" : quoted.getString("handle"));
            q.put("text", quotedText == null ? "" : quotedText);
            q.put("url", quoted.getString("url") == null ? "" : quoted.getString("url"));
            q.put("translation", text(quotedTranslation) != null && text(quotedText) != null
                    && !isEmptyOrLinkOnly(quotedText)
                    && !quotedTranslation.trim().equals(quotedText.trim())
                    ? quotedTranslation : null);
            view.put("quoted", q);
        } else {
            view.put("quoted", null);
        }
        view.put("media", mediaViews(post.getJSONArray("media"), item.getStrippedImages(),
                properties, now, compact, responsive));
        return view;
    }

    public static JSONObject withXArticle(JSONObject xPost, JSONObject xArticle) {
        if (xPost == null || xArticle == null || text(xArticle.getString("text")) == null) {
            return xPost;
        }
        List<String> parts = new ArrayList<>();
        String postText = xPost.getString("text");
        if (text(postText) != null) {
            parts.add(postText.trim());
        }
        String title = xArticle.getString("title");
        parts.add(title == null || title.isBlank() ? "【X 长文】" : "【X 长文】" + title);
        parts.add(xArticle.getString("text"));
        JSONObject merged = new JSONObject(true);
        merged.putAll(xPost);
        merged.put("text", String.join("\n\n", parts));
        return merged;
    }

    public static String xArticleBody(String postText, String articleHtml) {
        String words = postText == null ? "" : postText
                .replaceAll("(?i)https?://(?:www\\.)?(?:x|twitter)\\.com/i/article/\\d+", "")
                .trim();
        return (words.isEmpty() ? "" : textToHtml(words)) + (articleHtml == null ? "" : articleHtml);
    }

    public static boolean isEmptyOrLinkOnly(String text) {
        return text == null || text.replaceAll("(?i)https?://\\S+", "").trim().isEmpty();
    }

    public static String stripStrippedImages(String html, Object strippedImages) {
        List<String> stripped = HotspotJson.stringList(strippedImages);
        if (html == null || html.isBlank() || stripped.isEmpty()) {
            return html;
        }
        List<String> keys = stripped.stream().map(HotspotPublicViews::stripKey)
                .filter(value -> value != null && !value.isBlank()).toList();
        if (keys.isEmpty()) {
            return html;
        }
        Document document = Jsoup.parseBodyFragment(html);
        Element body = document.body();
        boolean changed = false;
        for (Element video : body.select("video[poster]")) {
            if (keys.contains(stripKey(video.attr("poster")))) {
                video.removeAttr("poster");
                changed = true;
            }
        }
        for (Element img : new ArrayList<>(body.select("img[src]"))) {
            if (!keys.contains(stripKey(img.attr("src")))) {
                continue;
            }
            changed = true;
            Element current = img.parent();
            img.remove();
            while (current != null && current != body) {
                String tag = current.tagName().toLowerCase(Locale.ROOT);
                if ("picture".equals(tag) && current.select("img, video").isEmpty()) {
                    Element parent = current.parent();
                    current.remove();
                    current = parent;
                    continue;
                }
                if (("a".equals(tag) || "p".equals(tag)) && current.text().isBlank()
                        && current.select("img, video, picture").isEmpty()) {
                    Element parent = current.parent();
                    current.remove();
                    current = parent;
                    continue;
                }
                if ("figure".equals(tag)
                        && current.select("img, video, picture, table, pre, blockquote").isEmpty()) {
                    Element nonCaption = current.clone();
                    nonCaption.select("figcaption").remove();
                    if (nonCaption.text().isBlank()) {
                        Element parent = current.parent();
                        current.remove();
                        current = parent;
                        continue;
                    }
                }
                break;
            }
        }
        return changed ? body.html() : html;
    }

    public static boolean isChineseText(String text, String language) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String declared = language == null ? null : language.trim().toLowerCase(Locale.ROOT)
                .split("[-_]")[0];
        if ("zh".equals(declared)) {
            return true;
        }
        if (declared != null && !declared.isBlank()
                && !List.of("und", "unknown", "other", "zxx").contains(declared)) {
            return false;
        }
        int letters = 0;
        int han = 0;
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
            if (script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA
                    || script == Character.UnicodeScript.HANGUL) {
                return false;
            }
            if (Character.isLetter(codePoint)) {
                letters++;
            }
            if (script == Character.UnicodeScript.HAN) {
                han++;
            }
        }
        return han > 0 && (letters < 200 || (double) han / letters >= 0.1d);
    }

    public static String textToHtml(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String normalized = text.replaceAll("\\r\\n?", "\n");
        List<String> paragraphs = List.of(PARAGRAPH_BREAK.split(normalized, -1));
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < paragraphs.size(); ) {
            String paragraph = paragraphs.get(i).trim();
            if (paragraph.isEmpty()) {
                i++;
                continue;
            }
            int run = listRun(paragraphs, i, true);
            if (run >= 2) {
                out.append(list(paragraphs.subList(i, i + run)));
                i += run;
                continue;
            }
            out.append(block(paragraph));
            i++;
        }
        return out.length() == 0 ? null : out.toString();
    }

    private static String block(String paragraph) {
        if (paragraph.startsWith("```")) {
            String code = paragraph.replaceFirst("^```[^\\n]*\\n?", "").replaceFirst("\\n?```$", "");
            return "<pre><code>" + escape(code) + "</code></pre>";
        }
        List<String> lines = new ArrayList<>();
        for (String line : paragraph.split("\\n", -1)) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        if (lines.isEmpty()) {
            return "";
        }
        boolean quoted = lines.stream().allMatch(line -> QUOTE_LINE.matcher(line).find());
        if (quoted) {
            return "<blockquote><p>" + inline(lines.stream()
                    .map(line -> QUOTE_LINE.matcher(line).replaceFirst(""))
                    .reduce((left, right) -> left + "<br>" + right).orElse(""))
                    + "</p></blockquote>";
        }
        if (lines.size() == 1) {
            Matcher heading = HEADING_LINE.matcher(lines.get(0));
            if (heading.matches()) {
                int level = Math.min(heading.group(1).length() + 1, 6);
                return "<h" + level + ">" + inline(heading.group(2)) + "</h" + level + ">";
            }
        }
        StringBuilder out = new StringBuilder();
        List<String> text = new ArrayList<>();
        for (int i = 0; i < lines.size(); ) {
            int run = listRun(lines, i, false);
            if (run < 2) {
                text.add(lines.get(i++));
                continue;
            }
            if (!text.isEmpty()) {
                out.append(paragraph(text));
                text.clear();
            }
            out.append(list(lines.subList(i, i + run)));
            i += run;
        }
        if (!text.isEmpty()) {
            out.append(paragraph(text));
        }
        return out.toString();
    }

    private static int listRun(List<String> lines, int from, boolean whole) {
        String kind = listKind(lines.get(from));
        if (whole && lines.get(from).contains("\n")) {
            return 0;
        }
        int end = from;
        while (kind != null && end < lines.size()
                && !(whole && lines.get(end).contains("\n"))
                && kind.equals(listKind(lines.get(end)))) {
            end++;
        }
        return end - from;
    }

    private static String listKind(String line) {
        Matcher matcher = LIST_ITEM.matcher(line);
        if (!matcher.find()) {
            return null;
        }
        return matcher.group(1) != null ? "ol" : "ul";
    }

    private static String list(List<String> lines) {
        Matcher first = LIST_ITEM.matcher(lines.get(0));
        String tag = first.find() && first.group(1) != null ? "ol" : "ul";
        String start = "ol".equals(tag) && first.group(1) != null
                && !"1".equals(first.group(1)) ? " start=\"" + Integer.parseInt(first.group(1)) + "\"" : "";
        StringBuilder out = new StringBuilder("<").append(tag).append(start).append(">");
        for (String line : lines) {
            String content = LIST_ITEM.matcher(line).replaceFirst("");
            out.append("<li>").append(inline(content)).append("</li>");
        }
        return out.append("</").append(tag).append(">").toString();
    }

    private static String paragraph(List<String> lines) {
        return "<p>" + lines.stream().map(HotspotPublicViews::inline)
                .reduce((left, right) -> left + "<br>" + right).orElse("") + "</p>";
    }

    private static String inline(String text) {
        Matcher matcher = INLINE.matcher(text);
        StringBuilder out = new StringBuilder();
        int at = 0;
        while (matcher.find()) {
            out.append(linkify(text.substring(at, matcher.start())));
            String token = matcher.group();
            if (token.startsWith("`")) {
                out.append("<code>").append(escape(token.substring(1, token.length() - 1))).append("</code>");
            } else if (token.startsWith("**")) {
                out.append("<strong>").append(linkify(token.substring(2, token.length() - 2)))
                        .append("</strong>");
            } else {
                Matcher link = LINK.matcher(token);
                if (link.matches()) {
                    out.append("<a href=\"").append(escape(link.group(2)))
                            .append("\" target=\"_blank\" rel=\"noopener noreferrer nofollow\">")
                            .append(escape(link.group(1))).append("</a>");
                } else {
                    out.append(escape(token));
                }
            }
            at = matcher.end();
        }
        out.append(linkify(text.substring(at)));
        return out.toString();
    }

    private static String linkify(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        Matcher matcher = URL.matcher(text);
        StringBuilder out = new StringBuilder();
        int at = 0;
        while (matcher.find()) {
            String url = matcher.group();
            String trailing = "";
            while (!url.isEmpty() && ".,;:!?，。；：！？".contains(url.substring(url.length() - 1))) {
                trailing = url.substring(url.length() - 1) + trailing;
                url = url.substring(0, url.length() - 1);
            }
            out.append(escape(text.substring(at, matcher.start())));
            out.append("<a href=\"").append(escape(url))
                    .append("\" target=\"_blank\" rel=\"noopener noreferrer nofollow\">")
                    .append(escape(url)).append("</a>").append(escape(trailing));
            at = matcher.end();
        }
        out.append(escape(text.substring(at)));
        return out.toString();
    }

    private static List<Map<String, Object>> mediaViews(JSONArray raw, Object strippedImages,
                                                        HotspotProperties properties, Instant now,
                                                        boolean compact, boolean responsive) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        List<String> stripped = HotspotJson.stringList(strippedImages).stream()
                .map(HotspotPublicViews::stripKey).toList();
        List<JSONObject> kept = new ArrayList<>();
        for (Object element : raw) {
            if (!(element instanceof JSONObject media)) {
                continue;
            }
            String url = media.getString("url");
            String poster = media.getString("poster");
            boolean video = "video".equals(media.getString("kind"));
            if (!video && url != null && stripped.contains(stripKey(url))) {
                continue;
            }
            if (poster != null && stripped.contains(stripKey(poster))) {
                JSONObject copy = new JSONObject(true);
                copy.putAll(media);
                copy.remove("poster");
                kept.add(copy);
            } else {
                kept.add(media);
            }
        }
        for (JSONObject media : kept) {
            String mode = compact || !responsive
                    ? (compact && kept.size() > 1 ? "card" : "thumb") : "full";
            Map<String, Object> view = mediaView(media, mode, responsive, properties, now);
            if (view == null) {
                continue;
            }
            out.add(view);
        }
        return out;
    }

    private static Map<String, Object> mediaView(JSONObject media, String mode, boolean responsive,
                                                 HotspotProperties properties, Instant now) {
        String url = media.getString("url");
        String poster = media.getString("poster");
        boolean video = "video".equals(media.getString("kind"));
        boolean detail = "full".equals(mode) && responsive;
        String proxiedUrl = HotspotMediaUrls.proxied(url,
                detail ? "reading" : mode, properties, now);
        if (proxiedUrl == null) {
            return null;
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("kind", video ? "video" : "image");
        view.put("url", proxiedUrl);
        if (responsive) {
            view.put("fullUrl", HotspotMediaUrls.proxied(url, "full", properties, now));
            if (!detail) {
                String srcSet = HotspotMediaUrls.srcSet(poster == null ? url : poster,
                        "card", properties, now);
                if (srcSet != null) {
                    view.put("srcSet", srcSet);
                }
            }
        }
        view.put("width", media.get("width") instanceof Number ? media.get("width") : null);
        view.put("height", media.get("height") instanceof Number ? media.get("height") : null);
        view.put("alt", media.get("alt"));
        view.put("poster", poster != null
                ? HotspotMediaUrls.proxied(poster, "card".equals(mode) ? "card" : "thumb",
                properties, now) : null);
        return view;
    }

    static String stripKey(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("data-sha256:")) {
            return trimmed;
        }
        if (trimmed.regionMatches(true, 0, "data:", 0, 5)) {
            return "data-sha256:" + HotspotJson.sha256(trimmed);
        }
        return trimmed;
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;");
    }
}
