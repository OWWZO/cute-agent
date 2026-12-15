package org.wwz.ai.domain.agent.runtime.llm;

import org.apache.commons.lang3.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 清洗供应商 chat template 泄漏到可见正文里的控制标记。
 *
 * <p>Hy 系模型会把 {@code <tool_calls:hash>} / {@code <arg_value:hash>} 这类
 * 模板标记当成普通文本输出（finish_reason=STOP、tool_call_count=0）。这些标记
 * 一旦进入终答，就会污染 {@code $$$} 文件段，导致附件卡整体解析失败。</p>
 */
public final class LlmControlTagSanitizer {

    private static final String BLOCK_TAG_NAMES =
            "tool_calls|tool_call|tool_responses|tool_response";

    /** 带 hash 后缀的标签只可能来自 chat template，正文里不会这样写。 */
    private static final Pattern HASHED_BLOCK = Pattern.compile(
            "(?is)<(" + BLOCK_TAG_NAMES + "):[0-9a-fA-F]{1,32}>.*?</\\1:[0-9a-fA-F]{1,32}>");

    private static final Pattern HASHED_TAG = Pattern.compile(
            "(?i)</?(?:tool_calls|tool_call|tool_sep|arg_key|arg_value|tool_responses|tool_response|think)"
                    + ":[0-9a-fA-F]{1,32}>");

    /** 无 hash 的闭合标签同样不可能是正文写法；开启标签则可能是正文在讨论协议。 */
    private static final Pattern BARE_CLOSE_TAG = Pattern.compile(
            "(?i)</(?:tool_calls|tool_call|tool_responses|tool_response)>");

    private static final Pattern EOS_TAG = Pattern.compile("(?i)<eos:[0-9a-fA-F]{1,32}>");

    private static final List<String> KNOWN_TAG_NAMES = List.of(
            "think", "tool_calls", "tool_call", "tool_sep",
            "arg_key", "arg_value", "tool_responses", "tool_response", "eos");

    private LlmControlTagSanitizer() {
    }

    /**
     * 终态清洗：完整控制块整段删除，残留标签按 token 删除。
     *
     * @param dropUnclosedBlocks 流结束时仍未闭合的块按协议垃圾整段丢弃
     */
    public static String sanitize(String text, boolean dropUnclosedBlocks) {
        if (StringUtils.isEmpty(text)) {
            return "";
        }
        String cleaned = HASHED_BLOCK.matcher(text).replaceAll("");
        if (dropUnclosedBlocks) {
            int unclosed = unclosedBlockStart(cleaned);
            if (unclosed >= 0) {
                cleaned = cleaned.substring(0, unclosed);
            }
        }
        cleaned = HASHED_TAG.matcher(cleaned).replaceAll("");
        cleaned = BARE_CLOSE_TAG.matcher(cleaned).replaceAll("");
        return EOS_TAG.matcher(cleaned).replaceAll("");
    }

    public static String sanitize(String text) {
        return sanitize(text, true);
    }

    /**
     * 流式清洗：跨 chunk 的标签不能先推给前端再撤回。
     *
     * <p>每次只放出“确定不会再被标签改写”的前缀，未闭合的标签/控制块留在
     * 缓冲区等下一个 chunk。这样直播帧本身就不含控制标记，前端“正文不回退”
     * 规则不会再把脏文本留在屏幕上。</p>
     */
    public static final class StreamingFilter {

        private final StringBuilder pending = new StringBuilder();

        public String append(String chunk) {
            if (StringUtils.isEmpty(chunk)) {
                return "";
            }
            pending.append(chunk);
            int cut = pendingCut(pending);
            if (cut < 0) {
                String head = pending.toString();
                pending.setLength(0);
                return sanitize(head);
            }
            if (cut == 0) {
                return "";
            }
            String head = pending.substring(0, cut);
            pending.delete(0, cut);
            return sanitize(head);
        }

        public String finish() {
            String tail = pending.toString();
            pending.setLength(0);
            return sanitize(tail, true);
        }
    }

    /**
     * 返回可以安全放出的前缀长度；-1 表示整个缓冲区都可以放出。
     */
    private static int pendingCut(CharSequence text) {
        int cut = incompleteTagStart(text);
        int unclosed = unclosedBlockStart(text);
        if (unclosed >= 0 && (cut < 0 || unclosed < cut)) {
            cut = unclosed;
        }
        return cut;
    }

    /**
     * 末尾可能正在拼一个标签时，把这段留给下一个 chunk。
     */
    private static int incompleteTagStart(CharSequence text) {
        int lastOpen = -1;
        for (int index = text.length() - 1; index >= 0; index--) {
            if (text.charAt(index) == '<') {
                lastOpen = index;
                break;
            }
        }
        if (lastOpen < 0 || lastOpen == text.length() - 1) {
            return lastOpen;
        }
        String fragment = text.subSequence(lastOpen, text.length()).toString();
        if (fragment.indexOf('>') >= 0) {
            return -1;
        }
        return looksLikeTagPrefix(fragment) ? lastOpen : -1;
    }

    private static boolean looksLikeTagPrefix(String fragment) {
        if (fragment.length() > 48) {
            return false;
        }
        String body = fragment.substring(1);
        if (body.startsWith("/")) {
            body = body.substring(1);
        }
        if (body.startsWith("｜")) {
            return true;
        }
        String name = body;
        String hash = null;
        int colon = body.indexOf(':');
        if (colon >= 0) {
            name = body.substring(0, colon);
            hash = body.substring(colon + 1);
        }
        if (hash != null && !hash.matches("[0-9a-fA-F]{0,32}")) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) {
            return true;
        }
        for (String known : KNOWN_TAG_NAMES) {
            if (known.startsWith(lower)) {
                return true;
            }
        }
        return false;
    }

    /** 找最早的未闭合控制块起点；按标签名各自配对，足以覆盖 tool_calls/tool_call 嵌套。 */
    private static int unclosedBlockStart(CharSequence text) {
        String value = text.toString();
        int earliest = -1;
        for (String name : BLOCK_TAG_NAMES.split("\\|")) {
            Pattern open = Pattern.compile("(?i)<" + name + ":[0-9a-fA-F]{1,32}>");
            Pattern close = Pattern.compile("(?i)</" + name + ":[0-9a-fA-F]{1,32}>");
            Matcher openMatcher = open.matcher(value);
            Matcher closeMatcher = close.matcher(value);
            boolean hasOpen = openMatcher.find();
            boolean hasClose = closeMatcher.find();
            int depth = 0;
            int blockStart = -1;
            while (hasOpen || hasClose) {
                if (hasOpen && (!hasClose || openMatcher.start() < closeMatcher.start())) {
                    if (depth == 0) {
                        blockStart = openMatcher.start();
                    }
                    depth++;
                    hasOpen = openMatcher.find();
                } else {
                    if (depth > 0) {
                        depth--;
                        if (depth == 0) {
                            blockStart = -1;
                        }
                    }
                    hasClose = closeMatcher.find();
                }
            }
            if (depth > 0 && (earliest < 0 || blockStart < earliest)) {
                earliest = blockStart;
            }
        }
        return earliest;
    }
}
