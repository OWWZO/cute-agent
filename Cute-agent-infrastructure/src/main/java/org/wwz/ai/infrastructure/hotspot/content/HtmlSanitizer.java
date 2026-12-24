package org.wwz.ai.infrastructure.hotspot.content;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.safety.Safelist;

import java.util.regex.Pattern;

/**
 * 外部正文只保留白名单标签与链接协议。
 */
public final class HtmlSanitizer {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Safelist SAFELIST = Safelist.relaxed()
            .addTags("figure", "figcaption", "picture", "source", "video", "hr", "del", "s", "mark", "sup", "sub")
            .removeTags("form", "input", "button", "textarea", "select", "option", "iframe", "script", "style")
            .addAttributes("video", "src", "poster", "controls", "width", "height")
            .addAttributes("source", "src", "type")
            .addAttributes("img", "src", "alt", "width", "height")
            .addAttributes("a", "href", "title")
            .preserveRelativeLinks(false);

    private HtmlSanitizer() {
    }

    public static String sanitize(String html, String baseUrl) {
        if (html == null || html.isBlank()) {
            return "";
        }
        Document.OutputSettings settings = new Document.OutputSettings().prettyPrint(false);
        return Jsoup.clean(html, baseUrl == null ? "" : baseUrl, SAFELIST, settings);
    }

    public static String text(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        return collapse(Jsoup.parse(html).text());
    }

    public static String collapse(String value) {
        return value == null ? "" : WHITESPACE.matcher(value).replaceAll(" ").trim();
    }
}
