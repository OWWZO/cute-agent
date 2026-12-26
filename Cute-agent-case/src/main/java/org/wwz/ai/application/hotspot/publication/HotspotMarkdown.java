package org.wwz.ai.application.hotspot.publication;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Elements;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 公开正文 HTML 转 Markdown，规则与 AIHOT 的 sanitizeBody + Turndown 输出保持一致。
 */
public final class HotspotMarkdown {

    private static final Set<String> ALLOWED_TAGS = Set.of(
            "p", "br", "hr", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li",
            "blockquote", "pre", "code", "table", "thead", "tbody", "tfoot", "tr", "th",
            "td", "caption", "a", "img", "figure", "figcaption", "strong", "em", "b",
            "i", "u", "s", "del", "sup", "sub", "mark", "span", "dl", "dt", "dd",
            "picture", "video", "source");
    private static final Set<String> DROP_WHOLE = Set.of(
            "script", "style", "noscript", "textarea", "option", "iframe", "object",
            "embed", "applet", "form", "input", "select", "button", "label", "fieldset",
            "legend", "svg", "link", "meta", "base", "title", "head", "template",
            "audio", "map", "area", "frame", "frameset", "track", "param",
            "annotation", "annotation-xml", "mglyph");
    private static final Set<String> KEEP_HTML = Set.of(
            "sup", "sub", "u", "mark", "dl", "video");
    private static final Pattern PROMO_CLASS = Pattern.compile(
            "(?:^|[-_])promo(?:$|[-_])", Pattern.CASE_INSENSITIVE);
    private static final Pattern RELATED_HEADING = Pattern.compile(
            "^related (?:articles|posts|stories|content|reading|coverage)$",
            Pattern.CASE_INSENSITIVE);

    private HotspotMarkdown() {
    }

    public static String bodyToMarkdown(String html) {
        return bodyToMarkdown(html, null);
    }

    public static String bodyToMarkdown(String html, String baseUrl) {
        if (html == null || html.isBlank()) {
            return "";
        }
        Document document = Jsoup.parseBodyFragment(html);
        Element body = document.body();
        sanitize(body, baseUrl);
        return new Renderer().renderChildren(body).trim().replaceAll("\\n{3,}", "\n\n");
    }

    private static void sanitize(Element body, String baseUrl) {
        for (String tag : DROP_WHOLE) {
            body.select(tag).remove();
        }
        for (Element source : new ArrayList<>(body.select("source"))) {
            if (!"video".equals(source.parent() == null ? "" : source.parent().tagName())) {
                source.remove();
            }
        }
        for (Element element : new ArrayList<>(body.select("[class]"))) {
            if (element.classNames().stream().anyMatch(name -> PROMO_CLASS.matcher(name).find())) {
                element.remove();
            }
        }
        for (Element section : new ArrayList<>(body.select("section"))) {
            if (section.select("article a[href]").isEmpty()) {
                continue;
            }
            Element heading = section.selectFirst("h2, h3");
            if (heading != null && RELATED_HEADING.matcher(heading.text().trim()).matches()) {
                section.remove();
            }
        }
        for (Element element : new ArrayList<>(body.getAllElements())) {
            if (element == body || element.parent() == null) {
                continue;
            }
            String tag = element.tagName().toLowerCase(Locale.ROOT);
            if (!ALLOWED_TAGS.contains(tag)) {
                element.unwrap();
                continue;
            }
            if ("h1".equals(tag)) {
                element.tagName("h2");
            } else if ("h6".equals(tag)) {
                element.tagName("h5");
            } else if ("div".equals(tag) || "section".equals(tag) || "article".equals(tag)) {
                element.tagName("p");
            }
        }
        for (Element element : new ArrayList<>(body.getAllElements())) {
            if (element == body) {
                continue;
            }
            if (!cleanAttributes(element, baseUrl)) {
                element.remove();
            }
        }
        for (Element element : new ArrayList<>(body.select("a, p"))) {
            if (element.text().isBlank() && element.select("img, video, picture").isEmpty()) {
                element.remove();
            }
        }
        for (Element paragraph : new ArrayList<>(body.select("a p"))) {
            if (paragraph.text().isBlank()) {
                paragraph.unwrap();
            }
        }
    }

    private static boolean cleanAttributes(Element element, String baseUrl) {
        String tag = element.tagName().toLowerCase(Locale.ROOT);
        if ("img".equals(tag)) {
            String src = firstNonBlank(
                    element.attr("data-src"),
                    element.attr("data-original"),
                    widestCandidate(element.attr("data-srcset")),
                    widestCandidate(element.attr("srcset")),
                    element.attr("src"));
            String resolved = resolveUrl(src, baseUrl, true);
            if (resolved == null) {
                return false;
            }
            String alt = element.attr("alt");
            String width = element.attr("width");
            String height = element.attr("height");
            String title = element.attr("title");
            element.clearAttributes();
            element.attr("src", resolved);
            putIfPresent(element, "alt", alt);
            putIfPresent(element, "width", width);
            putIfPresent(element, "height", height);
            putIfPresent(element, "title", title);
            return true;
        }
        if ("a".equals(tag)) {
            String href = resolveUrl(element.attr("href"), baseUrl, false);
            String title = element.attr("title");
            element.clearAttributes();
            putIfPresent(element, "href", href);
            putIfPresent(element, "title", title);
            return true;
        }
        if ("video".equals(tag)) {
            String src = resolveUrl(firstNonBlank(element.attr("src"), element.attr("data-src")),
                    baseUrl, false);
            String poster = resolveUrl(firstNonBlank(element.attr("poster"), element.attr("data-poster")),
                    baseUrl, false);
            String width = element.attr("width");
            String height = element.attr("height");
            String controls = element.attr("controls");
            String playsinline = element.attr("playsinline");
            String preload = element.attr("preload");
            element.clearAttributes();
            putIfPresent(element, "src", src);
            putIfPresent(element, "poster", poster);
            putIfPresent(element, "width", width);
            putIfPresent(element, "height", height);
            putIfPresent(element, "controls", controls);
            putIfPresent(element, "playsinline", playsinline);
            putIfPresent(element, "preload", preload);
            return true;
        }
        if ("source".equals(tag)) {
            String src = resolveUrl(firstNonBlank(element.attr("src"), element.attr("data-src")),
                    baseUrl, false);
            String type = element.attr("type");
            element.clearAttributes();
            putIfPresent(element, "src", src);
            putIfPresent(element, "type", type);
            return true;
        }
        if ("code".equals(tag) || "pre".equals(tag)) {
            String language = element.classNames().stream()
                    .filter(name -> name.matches("language-[\\w-]+"))
                    .findFirst().orElse(null);
            element.clearAttributes();
            putIfPresent(element, "class", language);
            return true;
        }
        if ("th".equals(tag) || "td".equals(tag)) {
            String align = element.attr("align");
            String colspan = element.attr("colspan");
            String rowspan = element.attr("rowspan");
            element.clearAttributes();
            putIfPresent(element, "align", align);
            putIfPresent(element, "colspan", colspan);
            putIfPresent(element, "rowspan", rowspan);
            return true;
        }
        for (Attribute attribute : new ArrayList<>(element.attributes().asList())) {
            element.removeAttr(attribute.getKey());
        }
        return true;
    }

    private static void putIfPresent(Element element, String key, String value) {
        if (value != null && !value.isBlank()) {
            element.attr(key, value);
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static String widestCandidate(String srcset) {
        if (srcset == null || srcset.isBlank()) {
            return null;
        }
        String best = null;
        double bestSize = -1;
        for (String entry : srcset.split("(?<=\\s\\d+(?:\\.\\d+)?[wx])\\s*,|,\\s+")) {
            String[] parts = entry.trim().split("\\s+");
            if (parts.length == 0 || parts[0].isBlank() || parts[0].toLowerCase(Locale.ROOT).startsWith("data:")) {
                continue;
            }
            double size = 1;
            if (parts.length > 1) {
                try {
                    size = Double.parseDouble(parts[1].replaceAll("[wxWX]$", ""));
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

    private static String resolveUrl(String raw, String baseUrl, boolean allowData) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        if (value.toLowerCase(Locale.ROOT).startsWith("data:")) {
            return allowData && value.matches("(?i)^data:image/[a-z0-9.+-]+[;,]") ? value : null;
        }
        try {
            URI uri = baseUrl == null || baseUrl.isBlank()
                    ? URI.create(value) : URI.create(baseUrl).resolve(value);
            String scheme = uri.getScheme();
            if (scheme == null || scheme.isBlank()) {
                return value;
            }
            return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                    ? uri.toString() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static final class Renderer {

        String renderChildren(Element element) {
            StringBuilder out = new StringBuilder();
            for (Node node : element.childNodes()) {
                out.append(render(node));
            }
            return out.toString();
        }

        private String render(Node node) {
            if (node instanceof TextNode text) {
                String value = text.getWholeText().replaceAll("[ \\t\\r\\n\\f]+", " ");
                if (value.isBlank() && node.parent() instanceof Element parent
                        && isBlockTag(parent.tagName())) {
                    return "";
                }
                return value;
            }
            if (!(node instanceof Element element)) {
                return "";
            }
            String tag = element.tagName().toLowerCase(Locale.ROOT);
            if (KEEP_HTML.contains(tag)) {
                return element.outerHtml();
            }
            return switch (tag) {
                case "p", "div", "section", "article" -> block(renderChildren(element));
                case "h1", "h2", "h3", "h4", "h5", "h6" -> heading(element, tag);
                case "br" -> "  \n";
                case "hr" -> "\n\n* * *\n\n";
                case "strong", "b" -> wrap("**", renderChildren(element));
                case "em", "i" -> wrap("_", renderChildren(element));
                case "del", "s" -> wrap("~~", renderChildren(element));
                case "code" -> inlineCode(element.wholeText());
                case "pre" -> codeBlock(element);
                case "blockquote" -> block(prefixLines(renderChildren(element).trim(), "> "));
                case "ul", "ol" -> block(renderList(element, 0));
                case "li" -> renderChildren(element);
                case "table" -> renderTable(element);
                case "a" -> renderLink(element);
                case "img" -> renderImage(element);
                case "figure", "figcaption" -> block(renderChildren(element));
                case "source" -> "";
                default -> renderChildren(element);
            };
        }

        private String heading(Element element, String tag) {
            int level = Math.max(1, Math.min(6, tag.charAt(1) - '0'));
            String content = renderChildren(element).trim();
            return content.isEmpty() ? "" : block("#".repeat(level) + " " + content);
        }

        private boolean isBlockTag(String tag) {
            return switch (tag.toLowerCase(Locale.ROOT)) {
                case "body", "p", "div", "section", "article", "h1", "h2", "h3", "h4",
                        "h5", "h6", "ul", "ol", "li", "blockquote", "pre", "table",
                        "thead", "tbody", "tfoot", "tr", "th", "td", "figure",
                        "figcaption", "dl", "dt", "dd" -> true;
                default -> false;
            };
        }

        private String block(String content) {
            String trimmed = content.trim();
            return trimmed.isEmpty() ? "" : "\n\n" + trimmed + "\n\n";
        }

        private String wrap(String delimiter, String content) {
            String trimmed = content.trim();
            return trimmed.isEmpty() ? "" : delimiter + trimmed + delimiter;
        }

        private String inlineCode(String code) {
            if (code == null || code.isEmpty()) {
                return "";
            }
            int maxRun = 0;
            int run = 0;
            for (int i = 0; i < code.length(); i++) {
                if (code.charAt(i) == '`') {
                    run++;
                    maxRun = Math.max(maxRun, run);
                } else {
                    run = 0;
                }
            }
            String fence = "`".repeat(maxRun + 1);
            String pad = code.startsWith("`") || code.endsWith("`") ? " " : "";
            return fence + pad + code + pad + fence;
        }

        private String codeBlock(Element element) {
            Element code = element.selectFirst("code");
            String text = code == null ? element.wholeText() : code.wholeText();
            if (text.endsWith("\n")) {
                text = text.substring(0, text.length() - 1);
            }
            String language = "";
            if (code != null) {
                for (String name : code.classNames()) {
                    if (name.matches("language-[\\w-]+")) {
                        language = name.substring("language-".length());
                        break;
                    }
                }
            }
            return "\n\n```" + language + "\n" + text + "\n```\n\n";
        }

        private String renderList(Element list, int depth) {
            boolean ordered = "ol".equals(list.tagName());
            int index = ordered ? parseStart(list.attr("start")) : 1;
            StringBuilder out = new StringBuilder();
            for (Element item : list.children()) {
                if (!"li".equals(item.tagName())) {
                    continue;
                }
                String marker = ordered ? index++ + ". " : "- ";
                StringBuilder content = new StringBuilder();
                List<String> nested = new ArrayList<>();
                for (Node child : item.childNodes()) {
                    if (child instanceof Element element
                            && ("ul".equals(element.tagName()) || "ol".equals(element.tagName()))) {
                        nested.add(renderList(element, depth + 1));
                    } else {
                        content.append(render(child));
                    }
                }
                StringBuilder line = new StringBuilder(marker).append(content.toString().trim());
                String indent = "    ".repeat(depth + 1);
                for (String nestedList : nested) {
                    String value = nestedList.trim();
                    if (!value.isEmpty()) {
                        line.append('\n').append(indent)
                                .append(value.replace("\n", "\n" + indent));
                    }
                }
                out.append(line).append('\n');
            }
            return out.toString();
        }

        private int parseStart(String value) {
            try {
                return value == null || value.isBlank() ? 1 : Integer.parseInt(value.trim());
            } catch (NumberFormatException e) {
                return 1;
            }
        }

        private String prefixLines(String content, String prefix) {
            if (content.isEmpty()) {
                return "";
            }
            StringBuilder out = new StringBuilder();
            String[] lines = content.split("\\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) {
                    out.append('\n');
                }
                out.append(prefix).append(lines[i]);
            }
            return out.toString();
        }

        private String renderLink(Element element) {
            String text = renderChildren(element).trim();
            String href = element.attr("href");
            if (href == null || href.isBlank()) {
                return text;
            }
            String title = element.attr("title");
            String suffix = title == null || title.isBlank()
                    ? "" : " \"" + title.replace("\"", "\\\"") + "\"";
            return "[" + text + "](" + href + suffix + ")";
        }

        private String renderImage(Element element) {
            String src = element.attr("src");
            if (src == null || src.isBlank()) {
                return "";
            }
            String alt = element.attr("alt");
            String title = element.attr("title");
            String suffix = title == null || title.isBlank()
                    ? "" : " \"" + title.replace("\"", "\\\"") + "\"";
            return "![" + (alt == null ? "" : alt) + "](" + src + suffix + ")";
        }

        private String renderTable(Element table) {
            Elements rows = table.select("tr");
            if (rows.isEmpty()) {
                return block(table.outerHtml());
            }
            int width = tableCells(rows.get(0)).size();
            boolean complex = table.select("table").size() > 1
                    || !table.select("[rowspan], [colspan], pre, ul, ol, dl").isEmpty()
                    || width == 0
                    || tableHeaders(rows.get(0)).size() != width;
            for (Element row : rows) {
                if (tableCells(row).size() != width) {
                    complex = true;
                }
            }
            if (complex) {
                return block(table.outerHtml());
            }
            List<String> lines = new ArrayList<>();
            lines.add(tableLine(cells(rows.get(0))));
            lines.add(tableLine(aligns(rows.get(0), width)));
            for (int i = 1; i < rows.size(); i++) {
                lines.add(tableLine(cells(rows.get(i))));
            }
            String caption = null;
            for (Element child : table.children()) {
                if ("caption".equals(child.tagName())) {
                    caption = renderChildren(child).trim();
                    break;
                }
            }
            String body = (caption == null || caption.isEmpty() ? "" : caption + "\n\n")
                    + String.join("\n", lines);
            return block(body);
        }

        private List<String> cells(Element row) {
            List<String> values = new ArrayList<>();
            for (Element cell : tableCells(row)) {
                String value = renderChildren(cell).trim()
                        .replace("|", "\\|")
                        .replaceAll("\\s*\\n\\s*", "<br>");
                values.add(value);
            }
            return values;
        }

        private List<String> aligns(Element row, int width) {
            List<String> values = new ArrayList<>();
            for (Element cell : tableCells(row)) {
                String align = cell.attr("align").toLowerCase(Locale.ROOT);
                values.add("right".equals(align) ? "---:"
                        : "center".equals(align) ? ":---:"
                        : "left".equals(align) ? ":---" : "---");
            }
            while (values.size() < width) {
                values.add("---");
            }
            return values;
        }

        private List<Element> tableCells(Element row) {
            List<Element> cells = new ArrayList<>();
            for (Element child : row.children()) {
                if ("th".equals(child.tagName()) || "td".equals(child.tagName())) {
                    cells.add(child);
                }
            }
            return cells;
        }

        private List<Element> tableHeaders(Element row) {
            List<Element> cells = new ArrayList<>();
            for (Element child : row.children()) {
                if ("th".equals(child.tagName())) {
                    cells.add(child);
                }
            }
            return cells;
        }

        private String tableLine(List<String> values) {
            return "| " + String.join(" | ", values) + " |";
        }
    }
}
