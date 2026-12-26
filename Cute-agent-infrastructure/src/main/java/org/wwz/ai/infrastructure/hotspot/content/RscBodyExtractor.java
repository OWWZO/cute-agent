package org.wwz.ai.infrastructure.hotspot.content;

import com.alibaba.fastjson.JSON;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.select.Elements;
import org.wwz.ai.domain.hotspot.content.ExtractedContent;
import org.wwz.ai.domain.hotspot.content.MediaItem;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从 Next.js App Router 的 Flight 脚本（self.__next_f.push）中回退提取正文。
 */
final class RscBodyExtractor {

    private static final int MIN_BODY_CHARS = 80;
    private static final Pattern PUSH_CHUNK = Pattern.compile(
            "(?:self|window)\\.__next_f\\.push\\(\\[1,(\"(?:[^\"\\\\]|\\\\.)*\")\\]\\)");
    private static final Pattern HEX_ID = Pattern.compile("^[0-9a-fA-F]*$");
    private static final Pattern NON_PROSE_PREFIX = Pattern.compile(
            "^(?:data:|<\\?xml\\b|<svg\\b|[\"']use strict[\"']\\s*;?|[!(]?\\s*(?:async\\s+)?function\\b"
                    + "|\\(\\s*(?:[^()]{0,120})?\\)\\s*=>|(?:window|globalThis|document|self)\\.[A-Za-z_$]"
                    + "|(?:var|let|const)(?:\\s+[A-Za-z_$][\\w$]*\\s*=|\\s*[{\\[])"
                    + "|(?:import|export)\\s+(?:default\\b|const\\b|let\\b|var\\b|function\\b|class\\b|type\\b|\\{|\\[|\\*)"
                    + "|@(?:font-face|media|keyframes|supports|layer|import|charset)\\b|:root\\b"
                    + "|(?:polygon|path|linear-gradient|radial-gradient)\\()", Pattern.CASE_INSENSITIVE);
    private static final Pattern SVG_PATH_START = Pattern.compile(
            "^[Mm]\\s*-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[\\s,]+-?(?:\\d+\\.?\\d*|\\.\\d+))*");
    private static final Pattern CSS_DECLARATION = Pattern.compile(
            "(?:^|[{;\\s])(?:--[a-z0-9-]+|font-family|font-weight|font-size|background(?:-color|-image)?"
                    + "|display|position|margin|padding|border(?:-radius)?|z-index|grid-template"
                    + "|flex-direction|color|opacity|transform|transition)\\s*:", Pattern.CASE_INSENSITIVE);
    private static final Pattern JS_RUNTIME = Pattern.compile(
            "\\b(?:Object\\.defineProperty|requestAnimationFrame|addEventListener|querySelector(?:All)?"
                    + "|localStorage|sessionStorage|documentElement|matchMedia|dataLayer|window\\.\\w+|document\\.\\w+)\\b");
    private static final Pattern CODE_BODY_PREFIX = Pattern.compile(
            "^(?:def\\s+\\w+\\s*\\(|class\\s+\\w+[\\s(:{]|import\\s+[\\w{*]|\\s*from\\s+[\\w.]+\\s+import\\b"
                    + "|#include\\b|package\\s+\\w+|func\\s+\\w+\\s*\\(|(?:public|private|protected)\\s+(?:class|static|void)\\b"
                    + "|SELECT\\s+.+\\s+FROM\\b)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BLOCK_TAG = Pattern.compile(
            "(?i)</?(?:p|div|li|h[1-6]|blockquote|figcaption|tr|dt|dd|caption|pre|section|article|aside|header|footer|br)\\b[^>]*>");
    private static final Pattern SCRIPT_STYLE = Pattern.compile(
            "(?is)<(script|style|noscript)[\\s\\S]*?</\\1>");
    private static final Pattern ANY_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern CJK_PUNCT = Pattern.compile("[。！？，、；：,.!?]");
    private static final Pattern ENGLISH_WORD = Pattern.compile("\\b[A-Za-z]{2,}\\b");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?。！？](?:\\s|$)");
    private static final Pattern CODE_SYMBOL = Pattern.compile("[{}\\[\\]();=<>\\\\]");
    private static final Pattern DIGIT = Pattern.compile("\\d");
    private static final Pattern CJK_OR_ALPHA = Pattern.compile("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}A-Za-z]");

    private RscBodyExtractor() {
    }

    static ExtractedContent extract(String html, String pageUrl) {
        Document document;
        try {
            document = Jsoup.parse(html, pageUrl);
        } catch (RuntimeException e) {
            return null;
        }
        String rsc = extractRscText(document);
        if (rsc.isBlank() || !isNaturalLanguageProse(rsc)) {
            return null;
        }
        List<String> paragraphs = new ArrayList<>();
        for (String line : rsc.split("\\n+")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !isNonProseRscChunk(trimmed)) {
                paragraphs.add(trimmed);
            }
        }
        if (paragraphs.isEmpty()) {
            return null;
        }
        StringBuilder rawHtml = new StringBuilder();
        for (String paragraph : paragraphs) {
            if (!rawHtml.isEmpty()) {
                rawHtml.append('\n');
            }
            rawHtml.append("<p>").append(escapeXml(paragraph)).append("</p>");
        }
        String bodyHtml = HtmlSanitizer.sanitize(rawHtml.toString(), pageUrl);
        String bodyText = HtmlSanitizer.text(bodyHtml);
        if (!isNaturalLanguageProse(bodyText)) {
            return null;
        }
        String title = firstNonBlank(
                meta(document, "meta[property='og:title']"),
                text(document.selectFirst("h1")),
                document.title());
        return ExtractedContent.builder()
                .title(title)
                .bodyHtml(bodyHtml)
                .bodyText(bodyText)
                .excerpt(excerpt(bodyText))
                .media(List.of())
                .ok(true)
                .build();
    }

    static String extractRscText(Document document) {
        StringBuilder payload = new StringBuilder();
        Elements scripts = document.select("script:not([src])");
        for (Element script : scripts) {
            String type = script.attr("type").toLowerCase();
            if (!type.isEmpty() && !"text/javascript".equals(type)
                    && !"application/javascript".equals(type)) {
                continue;
            }
            String text = script.data();
            if (!text.contains("__next_f.push")) {
                continue;
            }
            Matcher matcher = PUSH_CHUNK.matcher(text);
            while (matcher.find()) {
                try {
                    Object parsed = JSON.parse(matcher.group(1));
                    if (parsed instanceof String chunk) {
                        payload.append(chunk);
                    }
                } catch (RuntimeException ignored) {
                    // skip malformed chunk
                }
            }
        }
        if (payload.isEmpty()) {
            return "";
        }
        byte[] buf = payload.toString().getBytes(StandardCharsets.UTF_8);
        List<String> texts = new ArrayList<>();
        int pos = 0;
        while (pos < buf.length) {
            while (pos < buf.length && (buf[pos] == 0x0a || buf[pos] == 0x0d)) {
                pos++;
            }
            if (pos >= buf.length) {
                break;
            }
            int colon = indexOf(buf, (byte) 0x3a, pos);
            if (colon < 0) {
                break;
            }
            String id = new String(buf, pos, colon - pos, StandardCharsets.US_ASCII);
            if (!HEX_ID.matcher(id).matches()) {
                break;
            }
            if (colon + 1 < buf.length && buf[colon + 1] == 0x54) {
                int comma = indexOf(buf, (byte) 0x2c, colon + 2);
                if (comma < 0) {
                    break;
                }
                String lenHex = new String(buf, colon + 2, comma - colon - 2, StandardCharsets.US_ASCII);
                if (lenHex.isEmpty() || !HEX_ID.matcher(lenHex).matches()) {
                    break;
                }
                int len;
                try {
                    len = Integer.parseInt(lenHex, 16);
                } catch (NumberFormatException e) {
                    break;
                }
                if (len < 0 || comma + 1 + len > buf.length) {
                    break;
                }
                String chunk = new String(buf, comma + 1, len, StandardCharsets.UTF_8).trim();
                if (!chunk.isEmpty() && !isNonProseRscChunk(chunk)) {
                    String clean = htmlBlockText(chunk);
                    if (clean.isEmpty()) {
                        clean = stripTags(chunk);
                    }
                    if (!clean.isEmpty() && !isNonProseRscChunk(clean)) {
                        texts.add(clean);
                    }
                }
                pos = comma + 1 + len;
            } else {
                int nl = indexOf(buf, (byte) 0x0a, colon + 1);
                pos = nl < 0 ? buf.length : nl + 1;
            }
        }
        return String.join("\n", texts);
    }

    static boolean isNonProseRscChunk(String raw) {
        String s = raw.trim();
        if (s.isEmpty()) {
            return true;
        }
        if (NON_PROSE_PREFIX.matcher(s).find()) {
            return true;
        }
        if (SVG_PATH_START.matcher(s).find()) {
            String nonPath = s.replaceAll("[MmLlHhVvCcSsQqTtAaZz0-9.,+\\-\\s]", "");
            if (nonPath.length() <= s.length() * 0.05d) {
                return true;
            }
        }
        if ((s.startsWith("{") && s.endsWith("}")) || (s.startsWith("[") && s.endsWith("]"))) {
            if (s.contains("\"@context\"") || s.contains("\"@type\"")) {
                return true;
            }
            try {
                Object parsed = JSON.parse(s);
                if (parsed instanceof java.util.Map<?, ?> || parsed instanceof java.util.List<?>) {
                    return true;
                }
            } catch (RuntimeException ignored) {
                // not valid JSON
            }
        }
        if (s.contains("{") && s.contains("}")) {
            Matcher css = CSS_DECLARATION.matcher(s);
            int count = 0;
            while (css.find() && count < 2) {
                count++;
            }
            if (count >= 2) {
                return true;
            }
        }
        String[] tokens = s.split("\\s+");
        if (tokens.length >= 6) {
            int utility = 0;
            for (String token : tokens) {
                if (token.matches("(?i).*(?:\\[&[^]]*\\]|:(?:[a-z0-9_-]+|\\[[^]]+\\])|\\b(?:hover|focus|dark|sm|md|lg|xl):).*")) {
                    utility++;
                }
            }
            if ((double) utility / tokens.length >= 0.4d) {
                return true;
            }
        }
        if (JS_RUNTIME.matcher(s).find() && s.matches(".*[;{}].*")) {
            Matcher symbols = Pattern.compile("[{}();=]").matcher(s);
            int count = 0;
            while (symbols.find()) {
                count++;
            }
            if (count >= 6) {
                return true;
            }
        }
        return false;
    }

    static boolean isNaturalLanguageProse(String text) {
        String s = text.trim();
        if (s.length() < MIN_BODY_CHARS || CODE_BODY_PREFIX.matcher(s).find()) {
            return false;
        }
        String compact = s.replaceAll("\\s+", "");
        if (compact.isEmpty()) {
            return false;
        }
        int codeSymbols = count(CODE_SYMBOL, compact);
        if ((double) codeSymbols / compact.length() > 0.06d) {
            return false;
        }
        int digits = count(DIGIT, compact);
        if ((double) digits / compact.length() > 0.25d) {
            return false;
        }
        int letters = count(CJK_OR_ALPHA, compact);
        if ((double) letters / compact.length() < 0.55d) {
            return false;
        }
        int cjk = 0;
        for (int offset = 0; offset < compact.length(); ) {
            int cp = compact.codePointAt(offset);
            offset += Character.charCount(cp);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            if (script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL) {
                cjk++;
            }
        }
        if (cjk >= 40) {
            return count(CJK_PUNCT, s) >= 2;
        }
        Matcher words = ENGLISH_WORD.matcher(s);
        int wordCount = 0;
        int totalLength = 0;
        while (words.find()) {
            wordCount++;
            totalLength += words.group().length();
        }
        if (wordCount < 25) {
            return false;
        }
        double avg = (double) totalLength / wordCount;
        if (avg < 2.8d || avg > 12d) {
            return false;
        }
        return count(SENTENCE_END, s) >= 2;
    }

    private static int count(Pattern pattern, String value) {
        Matcher matcher = pattern.matcher(value);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private static int indexOf(byte[] buf, byte target, int from) {
        for (int i = from; i < buf.length; i++) {
            if (buf[i] == target) {
                return i;
            }
        }
        return -1;
    }

    static String htmlBlockText(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        String withBreaks = SCRIPT_STYLE.matcher(html).replaceAll(" ");
        withBreaks = BLOCK_TAG.matcher(withBreaks).replaceAll("\n");
        String stripped = ANY_TAG.matcher(withBreaks).replaceAll(" ");
        stripped = Parser.unescapeEntities(stripped, false);
        List<String> lines = new ArrayList<>();
        for (String line : stripped.split("\n+")) {
            String collapsed = WHITESPACE.matcher(line).replaceAll(" ").trim();
            if (!collapsed.isEmpty()) {
                lines.add(collapsed);
            }
        }
        return String.join("\n", lines);
    }

    private static String stripTags(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        String stripped = ANY_TAG.matcher(html).replaceAll(" ");
        stripped = Parser.unescapeEntities(stripped, false);
        return WHITESPACE.matcher(stripped).replaceAll(" ").trim();
    }

    private static String meta(Document document, String selector) {
        Element element = document.selectFirst(selector);
        return element == null ? "" : element.attr("content").trim();
    }

    private static String text(Element element) {
        return element == null ? "" : element.text().trim();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static String excerpt(String text) {
        String collapsed = HtmlSanitizer.collapse(text);
        return collapsed.length() <= 320 ? collapsed : collapsed.substring(0, 320);
    }

    private static String escapeXml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
