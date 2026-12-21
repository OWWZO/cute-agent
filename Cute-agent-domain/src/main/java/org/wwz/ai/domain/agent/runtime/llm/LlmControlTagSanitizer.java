package org.wwz.ai.domain.agent.runtime.llm;

import org.apache.commons.lang3.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    /**
     * 控制块的开/闭标签按名字预编译一次。
     * <p>旧实现每次调用都 {@code Pattern.compile} 8 个正则，流式场景下每 chunk 都编译，
     * 长输出时既费 CPU 又制造大量短命对象。</p>
     */
    private static final Map<String, Pattern> BLOCK_OPEN = new HashMap<>();
    private static final Map<String, Pattern> BLOCK_CLOSE = new HashMap<>();

    static {
        for (String name : BLOCK_TAG_NAMES.split("\\|")) {
            BLOCK_OPEN.put(name, Pattern.compile("(?i)<" + name + ":[0-9a-fA-F]{1,32}>"));
            BLOCK_CLOSE.put(name, Pattern.compile("(?i)</" + name + ":[0-9a-fA-F]{1,32}>"));
        }
    }

    /** 标签最长可能长度：名字 + hash + 尖括号，超过就该当普通文本。 */
    private static final int MAX_TAG_CHARS = 64;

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

        /**
         * 未闭合块最多扣留这么多字符。超过就按普通文本放行头部，
         * 只保留尾部窗口——否则模型不闭合正文时输出会永久停滞。
         */
        private static final int MAX_PENDING_CHARS = 64 * 1024;
        private static final int RETAIN_TAIL_CHARS = 16 * 1024;

        private final StringBuilder pending = new StringBuilder();

        public String append(String chunk) {
            if (StringUtils.isEmpty(chunk)) {
                return "";
            }
            pending.append(chunk);
            if (pending.length() > MAX_PENDING_CHARS) {
                return releaseOverflow();
            }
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

        /**
         * 超限释放：先按正常规则放安全前缀；若仍超限，说明被未闭合控制块卡住，
         * 把头部当普通文本放出（开标签被 sanitize 掉），只留尾部窗口。
         */
        private String releaseOverflow() {
            StringBuilder out = new StringBuilder();
            int cut = pendingCut(pending);
            if (cut < 0) {
                cut = pending.length();
            }
            if (cut > 0) {
                out.append(sanitize(pending.substring(0, cut)));
                pending.delete(0, cut);
            }
            if (pending.length() > MAX_PENDING_CHARS) {
                int release = pending.length() - RETAIN_TAIL_CHARS;
                out.append(sanitize(pending.substring(0, release), false));
                pending.delete(0, release);
            }
            return out.toString();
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
        return scanCut(text);
    }

    /**
     * 单次扫描同时求出「未闭合控制块起点」与「末尾半截标签起点」。
     * <p>旧实现按标签名各扫一遍 + {@code toString()} 复制整段缓冲，
     * 长扣留时是 O(n²)。这里只读原缓冲、每个字符最多看一次。</p>
     */
    private static int scanCut(CharSequence text) {
        int length = text.length();
        int depth = 0;
        int blockStart = -1;
        int incomplete = -1;
        int index = 0;
        while (index < length) {
            if (text.charAt(index) != '<') {
                index++;
                continue;
            }
            int end = tagEnd(text, index);
            if (end < 0) {
                // 没有 '>'：只有看起来像标签前缀才扣留，正文里的 '<' 正常放行。
                if (looksLikeTagPrefix(text.subSequence(index, length).toString())) {
                    incomplete = index;
                }
                break;
            }
            String name = tagName(text, index, end);
            if (name != null && BLOCK_OPEN.containsKey(name)) {
                if (text.charAt(index + 1) == '/') {
                    if (depth > 0) {
                        depth--;
                        if (depth == 0) {
                            blockStart = -1;
                        }
                    }
                } else {
                    if (depth == 0) {
                        blockStart = index;
                    }
                    depth++;
                }
            }
            index = end + 1;
        }
        if (depth > 0 && blockStart >= 0) {
            return blockStart;
        }
        return incomplete;
    }

    /** 返回标签的 '>' 位置；窗口内找不到或不可能是标签时返回 -1。 */
    private static int tagEnd(CharSequence text, int start) {
        int limit = Math.min(text.length(), start + MAX_TAG_CHARS);
        for (int index = start + 1; index < limit; index++) {
            char ch = text.charAt(index);
            if (ch == '>') {
                return index;
            }
            if (ch == '<') {
                return -1;
            }
        }
        return -1;
    }

    /** 解析 {@code <name:hash>} / {@code </name:hash>} 的 name；不是这种形状返回 null。 */
    private static String tagName(CharSequence text, int start, int end) {
        int cursor = start + 1;
        if (cursor < end && text.charAt(cursor) == '/') {
            cursor++;
        }
        int nameStart = cursor;
        while (cursor < end && (Character.isLetterOrDigit(text.charAt(cursor))
                || text.charAt(cursor) == '_')) {
            cursor++;
        }
        if (cursor == nameStart || cursor >= end || text.charAt(cursor) != ':') {
            return null;
        }
        String hash = text.subSequence(cursor + 1, end).toString();
        if (hash.isEmpty() || !hash.matches("[0-9a-fA-F]{1,32}")) {
            return null;
        }
        return text.subSequence(nameStart, cursor).toString().toLowerCase(Locale.ROOT);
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

    /** 找最早的未闭合控制块起点（终态清洗用）。 */
    private static int unclosedBlockStart(CharSequence text) {
        String value = text.toString();
        int earliest = -1;
        for (Map.Entry<String, Pattern> entry : BLOCK_OPEN.entrySet()) {
            Matcher openMatcher = entry.getValue().matcher(value);
            Matcher closeMatcher = BLOCK_CLOSE.get(entry.getKey()).matcher(value);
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
            if (depth > 0 && blockStart >= 0 && (earliest < 0 || blockStart < earliest)) {
                earliest = blockStart;
            }
        }
        return earliest;
    }
}
