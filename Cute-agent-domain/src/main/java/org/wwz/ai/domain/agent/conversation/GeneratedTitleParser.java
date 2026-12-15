package org.wwz.ai.domain.agent.conversation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.SessionTitlePolicy;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把模型输出清洗成可展示的会话标题。
 * <p>兼容 {@code <think>} 包裹、Markdown fenced JSON、裸 JSON 和纯文本首行；
 * 任何无法得到有效标题的输入都返回 empty，由调用方保留 first_input。</p>
 */
public final class GeneratedTitleParser {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final int MAX_RAW_INPUT_CHARS = 4096;
    private static final Pattern THINK_BLOCK =
            Pattern.compile("(?is)<think\\b[^>]*>.*?</think\\s*>");
    private static final Pattern FENCED_BLOCK =
            Pattern.compile("(?s)```(?:json|JSON)?\\s*(.*?)```");
    private static final Pattern LEADING_MARKDOWN = Pattern.compile("^[#*_`\\s]+");
    private static final Pattern TRAILING_MARKDOWN = Pattern.compile("[*_`\\s]+$");
    private static final Pattern TRAILING_PUNCTUATION =
            Pattern.compile("[。．.，,；;：:！!？?、\\s]+$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern MEANINGFUL_CHAR = Pattern.compile(".*[\\p{L}\\p{N}].*");
    private static final String QUOTE_CHARS = "\"'“”‘’「」『』";
    private static final Set<String> GENERIC_TITLES = Set.of(
            "新会话", "会话标题", "用户请求", "问题", "无标题", "untitled", "new chat"
    );

    private GeneratedTitleParser() {
    }

    public static Optional<String> parse(String raw, int maxTitleChars) {
        String defaulted = StringUtils.defaultString(raw);
        if (defaulted.length() > MAX_RAW_INPUT_CHARS) {
            return Optional.empty();
        }
        String text = THINK_BLOCK.matcher(defaulted).replaceAll(" ");
        String normalized = unwrapFence(text);
        if (StringUtils.isBlank(normalized)) {
            return Optional.empty();
        }
        String candidate = jsonTitle(normalized).orElseGet(() -> firstNonBlankLine(normalized));
        return clean(candidate, maxTitleChars);
    }

    private static String unwrapFence(String text) {
        Matcher matcher = FENCED_BLOCK.matcher(text);
        return matcher.find() ? matcher.group(1) : text;
    }

    private static Optional<String> jsonTitle(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return Optional.empty();
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(text.substring(start, end + 1));
            JsonNode titleNode = root != null && root.isObject() ? root.get("title") : null;
            String title = titleNode != null && !titleNode.isNull() && titleNode.isValueNode()
                    ? titleNode.asText()
                    : null;
            return StringUtils.isBlank(title) ? Optional.empty() : Optional.of(title);
        } catch (Exception ignored) {
            return Optional.empty();
        }
    }

    private static String firstNonBlankLine(String text) {
        for (String line : text.split("\\R")) {
            if (StringUtils.isNotBlank(line)) {
                return line;
            }
        }
        return "";
    }

    private static Optional<String> clean(String raw, int maxTitleChars) {
        String title = StringUtils.trimToEmpty(raw);
        title = LEADING_MARKDOWN.matcher(title).replaceAll("");
        title = TRAILING_MARKDOWN.matcher(title).replaceAll("");
        title = stripQuotes(title);
        title = TRAILING_PUNCTUATION.matcher(title).replaceAll("");
        title = WHITESPACE.matcher(title).replaceAll(" ").trim();
        if (title.isEmpty()
                || !MEANINGFUL_CHAR.matcher(title).matches()
                || GENERIC_TITLES.contains(title.toLowerCase(Locale.ROOT))) {
            return Optional.empty();
        }
        return Optional.of(SessionTitlePolicy.truncateWithEllipsis(title, maxTitleChars));
    }

    private static String stripQuotes(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && QUOTE_CHARS.indexOf(value.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && QUOTE_CHARS.indexOf(value.charAt(end - 1)) >= 0) {
            end--;
        }
        return value.substring(start, end);
    }

}
