package org.wwz.ai.infrastructure.hotspot.content;

import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.util.stream.Collectors;

/**
 * 已清洗 HTML 转 Markdown，保留标题、列表、引用、代码、链接与图片。
 */
public final class MarkdownConverter {

    private MarkdownConverter() {
    }

    public static String toMarkdown(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        Element body = org.jsoup.Jsoup.parseBodyFragment(html).body();
        StringBuilder out = new StringBuilder();
        renderChildren(body, out);
        return out.toString().replaceAll("\\n{3,}", "\n\n").trim();
    }

    private static void renderChildren(Element element, StringBuilder out) {
        for (Node node : element.childNodes()) {
            render(node, out);
        }
    }

    private static void render(Node node, StringBuilder out) {
        if (node instanceof TextNode text) {
            out.append(text.text());
            return;
        }
        if (!(node instanceof Element element)) {
            return;
        }
        String tag = element.tagName().toLowerCase();
        switch (tag) {
            case "h1", "h2", "h3", "h4", "h5", "h6" -> {
                out.append("\n\n").append("#".repeat(Math.max(1, Math.min(6, tag.charAt(1) - '0'))))
                        .append(' ');
                renderChildren(element, out);
                out.append("\n\n");
            }
            case "p" -> {
                out.append("\n\n");
                renderChildren(element, out);
                out.append("\n\n");
            }
            case "br" -> out.append("  \n");
            case "strong", "b" -> {
                out.append("**");
                renderChildren(element, out);
                out.append("**");
            }
            case "em", "i" -> {
                out.append("*");
                renderChildren(element, out);
                out.append("*");
            }
            case "code" -> {
                if (!"pre".equals(element.parent() == null ? "" : element.parent().tagName())) {
                    out.append('`');
                }
                out.append(element.text());
                if (!"pre".equals(element.parent() == null ? "" : element.parent().tagName())) {
                    out.append('`');
                }
            }
            case "pre" -> out.append("\n\n```\n").append(element.text()).append("\n```\n\n");
            case "blockquote" -> {
                out.append("\n\n");
                String inner = element.text();
                out.append(inner.lines().map(line -> "> " + line).collect(Collectors.joining("\n")));
                out.append("\n\n");
            }
            case "ul", "ol" -> {
                out.append("\n\n");
                int index = 1;
                for (Element li : element.children()) {
                    if ("li".equals(li.tagName())) {
                        out.append("ol".equals(tag) ? index++ + ". " : "- ");
                        renderChildren(li, out);
                        out.append('\n');
                    }
                }
                out.append('\n');
            }
            case "a" -> {
                String href = element.attr("href");
                String label = element.text();
                if (href.isBlank()) {
                    out.append(label);
                } else {
                    out.append('[').append(label.isBlank() ? href : label).append("](").append(href).append(')');
                }
            }
            case "img" -> {
                String src = element.attr("src");
                if (!src.isBlank()) {
                    out.append("![").append(element.attr("alt")).append("](").append(src).append(')');
                }
            }
            case "hr" -> out.append("\n\n---\n\n");
            default -> renderChildren(element, out);
        }
    }
}
