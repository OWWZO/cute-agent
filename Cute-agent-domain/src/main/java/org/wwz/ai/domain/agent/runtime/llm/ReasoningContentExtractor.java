package org.wwz.ai.domain.agent.runtime.llm;

import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从供应商无关的 LLM 响应中拆出 reasoning / content 两路。
 */
public final class ReasoningContentExtractor {

    public static final String METADATA_REASONING_CONTENT = "reasoningContent";
    public static final String METADATA_REASONING = "reasoning";
    public static final String METADATA_THINKING = "thinking";

    public static final String EVENT_TYPE = "llm_reasoning";

    /**
     * Hy 系模板会把 hash 后缀写进 think 标记（{@code <think:6124c78e>}）。
     * 只认裸 {@code <think>} 会让这类思考块整段漏进可见正文。
     */
    private static final Pattern THINK_BLOCK = Pattern.compile(
            "(?is)<think(?::[0-9a-fA-F]{1,32})?>(.*?)</think(?::[0-9a-fA-F]{1,32})?>");
    private static final Pattern THINK_OPEN = Pattern.compile(
            "(?i)<think(?::[0-9a-fA-F]{1,32})?>");
    /**
     * 上游偶尔只保留闭合标记（开标签被适配层吞掉）。此时闭合标记之前
     * 都是思考正文，之后才是可见内容；按最后一个闭合标记切开即可。
     */
    private static final Pattern THINK_CLOSE = Pattern.compile(
            "(?i)</think(?::[0-9a-fA-F]{1,32})?>");

    private ReasoningContentExtractor() {
    }

    public record SplitResult(String content, String reasoningContent) {
        public static SplitResult empty() {
            return new SplitResult(null, null);
        }

        public boolean hasReasoning() {
            return StringUtils.isNotBlank(reasoningContent);
        }

        public boolean hasContent() {
            return StringUtils.isNotBlank(content);
        }
    }

    public static SplitResult splitFromResponse(LlmResponse response) {
        if (response == null) {
            return SplitResult.empty();
        }
        return split(response.getContent(), response.getReasoningContent());
    }

    /** 流式单 chunk 的 reasoning 增量，保留 token 前导/尾随空格。 */
    public static String extractDeltaReasoning(LlmStreamEvent event) {
        return event == null ? null : emptyToNull(event.getReasoningContent());
    }

    /** 流式单 chunk 的 content 增量，保留 token 空格。 */
    public static String extractDeltaContent(LlmStreamEvent event) {
        return event == null ? null : emptyToNull(event.getContent());
    }

    /**
     * 整轮结果拆分：可对最终全文 trim 两端；流式 delta 不应调用此方法。
     */
    public static SplitResult split(String rawContent, String rawReasoning) {
        String reasoning = emptyToNull(rawReasoning);
        String content = rawContent;

        if (StringUtils.isNotEmpty(content)) {
            ThinkSplit thinkSplit = splitThinkTags(content);
            if (StringUtils.isNotEmpty(thinkSplit.reasoning())) {
                reasoning = joinReasoning(reasoning, thinkSplit.reasoning());
            }
            content = thinkSplit.content();
        }

        return new SplitResult(trimEndsToNull(content), trimEndsToNull(reasoning));
    }

    public static String extractReasoningMetadata(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return null;
        }
        // 流式单 chunk 的 reasoning 走这里：只做 "null" 归一，不能 trim，
        // 否则 token 边界的前导空格/换行会被逐 chunk 吃掉，思考正文粘成一行。
        return firstNonEmpty(
                asStringOrNull(metadata.get(METADATA_REASONING_CONTENT)),
                asStringOrNull(metadata.get(METADATA_REASONING)),
                asStringOrNull(metadata.get(METADATA_THINKING)),
                asStringOrNull(metadata.get("reasoning_content")));
    }

    private record ThinkSplit(String content, String reasoning) {
    }

    private static ThinkSplit splitThinkTags(String text) {
        if (StringUtils.isBlank(text)) {
            return new ThinkSplit(text, null);
        }
        Matcher matcher = THINK_BLOCK.matcher(text);
        List<String> reasoningParts = new ArrayList<>();
        StringBuffer visible = new StringBuffer();
        while (matcher.find()) {
            String body = matcher.group(1);
            if (StringUtils.isNotBlank(body)) {
                reasoningParts.add(body.trim());
            }
            matcher.appendReplacement(visible, "");
        }
        matcher.appendTail(visible);

        String remainder = visible.toString();
        String reasoningTail = null;
        Matcher openMatcher = THINK_OPEN.matcher(remainder);
        int openIdx = -1;
        int openEnd = -1;
        while (openMatcher.find()) {
            openIdx = openMatcher.start();
            openEnd = openMatcher.end();
        }
        if (openIdx >= 0) {
            reasoningTail = remainder.substring(openEnd).trim();
            remainder = remainder.substring(0, openIdx);
        }
        Matcher closeMatcher = THINK_CLOSE.matcher(remainder);
        int closeEnd = -1;
        while (closeMatcher.find()) {
            closeEnd = closeMatcher.end();
        }
        if (closeEnd >= 0) {
            // 闭合标记本身不进 reasoning，避免前端思考区显示 `</think:hash>`。
            reasoningTail = joinReasoning(
                    remainder.substring(0, closeEnd).replaceFirst("(?i)</think(?::[0-9a-fA-F]{1,32})?>$", "").trim(),
                    reasoningTail);
            remainder = remainder.substring(closeEnd);
        }

        String reasoning = joinReasoning(
                reasoningParts.isEmpty() ? null : String.join("\n", reasoningParts),
                reasoningTail);
        // 分块路径可能停在未闭合标签中间，这里只删已确定的标记，不丢弃后文。
        return new ThinkSplit(LlmControlTagSanitizer.sanitize(remainder, false), reasoning);
    }

    private static String joinReasoning(String left, String right) {
        if (StringUtils.isEmpty(left)) {
            return emptyToNull(right);
        }
        if (StringUtils.isEmpty(right)) {
            return emptyToNull(left);
        }
        return left + "\n" + right;
    }

    private static String firstNonEmpty(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (StringUtils.isNotEmpty(value)) {
                return value;
            }
        }
        return null;
    }

    /** 保留首尾空白的取值：流式 delta 依赖它保住 token 边界的空格与换行。 */
    private static String asStringOrNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isEmpty() || "null".equals(text) ? null : text;
    }

    private static String emptyToNull(String value) {
        return StringUtils.isEmpty(value) ? null : value;
    }

    private static String trimEndsToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
