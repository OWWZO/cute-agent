package org.wwz.ai.domain.agent.runtime.llm;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillPromptIndexBuilder;

import java.util.ArrayList;
import java.util.List;

/**
 * 只服务 ContextMeter 的展示估算器。
 *
 * <p>公式与 zCode 对齐：中文按 2 个字符、其余按 1 个字符，再除以 3。
 * 压缩阈值、工具 observation 预算仍使用 {@link TokenCounter} 的旧口径，禁止复用本类。</p>
 */
public final class ContextUsageEstimator {

    public static final String TOKEN_METHOD = "estimated";
    public static final String TOKENIZER = "zcode.estimateTokens.v1";

    private static final String SOURCE_MESSAGES = "messages";
    private static final String SOURCE_SYSTEM_PROMPT = "system_prompt";
    private static final String SOURCE_META_USER_CONTEXT = "meta_user_context";
    private static final String SOURCE_SKILLS = "skills";
    private static final String SOURCE_OPENUI = "openui_protocol";
    private static final String SOURCE_LONG_TERM_MEMORY = "long_term_memory";
    private static final String SOURCE_SYSTEM_TOOLS = "system_tool_schemas";
    private static final String SOURCE_MCP_TOOLS = "mcp_tool_schemas";

    private static final String OPENUI_MARKER = "# 可选输出通道：openui 智能界面";
    private static final String LTM_GUIDANCE_MARKER = "You have persistent memory across sessions.";
    private static final String LTM_SNAPSHOT_TITLE = "MEMORY (curated notes)";
    private static final String LTM_SEPARATOR = "══════════════════════════════════════════════";
    private static final String SKILL_HEADER_MARKER = "# Skills\n";

    private ContextUsageEstimator() {
    }

    public static int estimateText(String text) {
        if (StringUtils.isEmpty(text)) {
            return 0;
        }
        int chinese = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= '\u4E00' && ch <= '\u9FFF') {
                chinese++;
            }
        }
        int other = text.length() - chinese;
        return (chinese * 2 + other + 2) / 3;
    }

    public static List<ContextUsageBreakdownItem> breakdown(PromptShape shape, TokenCounter counter) {
        if (shape == null) {
            return List.of();
        }
        TokenCounter effectiveCounter = counter == null ? new TokenCounter() : counter;
        String system = content(shape.getSystemMessage());
        String skillBlock = extractSkillBlock(system);
        int skillHeaderStart = system.lastIndexOf(SKILL_HEADER_MARKER);
        int skillBoundaryStart = skillHeaderStart >= 0
                ? skillHeaderStart
                : system.indexOf(SkillPromptIndexBuilder.AVAILABLE_SKILLS_OPEN);
        int ltmStart = findLongTermMemoryStart(system);
        int openUiStart = system.indexOf(OPENUI_MARKER);
        int openUiEnd = firstIndexAfter(openUiStart, ltmStart, skillBoundaryStart);
        if (openUiEnd < 0) {
            openUiEnd = system.length();
        }
        String openUiBlock = slice(system, openUiStart, openUiEnd);
        int ltmEnd = skillBoundaryStart >= 0 ? skillBoundaryStart : system.length();
        String ltmBlock = slice(system, ltmStart, ltmEnd);
        String systemWithoutDynamicBlocks = removeBlocks(system, openUiBlock, ltmBlock, skillBlock);

        List<ContextUsageBreakdownItem> items = new ArrayList<>();
        add(items, SOURCE_SYSTEM_PROMPT, systemWithoutDynamicBlocks);
        add(items, SOURCE_OPENUI, openUiBlock);
        add(items, SOURCE_LONG_TERM_MEMORY, ltmBlock);
        addMetaUserContext(items, shape.getMessages(), effectiveCounter);
        add(items, SOURCE_SKILLS, skillBlock);

        int messageChars = 0;
        int messageTokens = shape.getMessages() != null && !shape.getMessages().isEmpty()
                ? TokenCounter.FORMAT_TOKENS
                : 0;
        int messageCount = 0;
        if (shape.getMessages() != null) {
            for (Message message : shape.getMessages()) {
                if (message == null || message.getRole() == RoleType.SYSTEM || isMetaUserContext(message)) {
                    continue;
                }
                messageCount++;
                messageChars += messageChars(message);
                messageTokens += effectiveCounter.estimateOneMessage(message);
            }
        }
        if (messageCount > 0) {
            items.add(item(SOURCE_MESSAGES, messageChars, messageTokens, "medium"));
        }

        int systemToolsChars = 0;
        int systemToolsTokens = 0;
        int mcpToolsChars = 0;
        int mcpToolsTokens = 0;
        for (TokenCounter.ToolSchemaEstimate tool : effectiveCounter.estimateToolSchemas(shape.getTools())) {
            if (tool.mcp()) {
                mcpToolsChars += tool.chars();
                mcpToolsTokens += tool.tokens();
            } else {
                systemToolsChars += tool.chars();
                systemToolsTokens += tool.tokens();
            }
        }
        if (systemToolsTokens > 0) {
            items.add(item(SOURCE_SYSTEM_TOOLS, systemToolsChars, systemToolsTokens, "low"));
        }
        if (mcpToolsTokens > 0) {
            items.add(item(SOURCE_MCP_TOOLS, mcpToolsChars, mcpToolsTokens, "low"));
        }
        return List.copyOf(items);
    }

    private static void addMetaUserContext(List<ContextUsageBreakdownItem> items,
                                           List<Message> messages,
                                           TokenCounter counter) {
        int chars = 0;
        int tokens = 0;
        int count = 0;
        if (messages != null) {
            for (Message message : messages) {
                if (!isMetaUserContext(message)) {
                    continue;
                }
                count++;
                chars += messageChars(message);
                tokens += counter.estimateOneMessage(message);
            }
        }
        if (count > 0) {
            items.add(item(SOURCE_META_USER_CONTEXT, chars, tokens, "medium"));
        }
    }

    private static void add(List<ContextUsageBreakdownItem> items, String source, String text) {
        if (StringUtils.isEmpty(text)) {
            return;
        }
        items.add(item(source, text.length(), estimateText(text), "medium"));
    }

    private static ContextUsageBreakdownItem item(String source, int chars, int tokens, String confidence) {
        return ContextUsageBreakdownItem.builder()
                .source(source)
                .chars(Math.max(0, chars))
                .tokens(Math.max(0, tokens))
                .tokenMethod(TOKEN_METHOD)
                .confidence(confidence)
                .tokenizer(TOKENIZER)
                .build();
    }

    static String extractSkillBlock(String system) {
        if (StringUtils.isEmpty(system)) {
            return "";
        }
        int start = system.indexOf(SkillPromptIndexBuilder.AVAILABLE_SKILLS_OPEN);
        if (start < 0) {
            return "";
        }
        int end = system.indexOf(SkillPromptIndexBuilder.AVAILABLE_SKILLS_CLOSE, start);
        if (end < 0) {
            return "";
        }
        end += SkillPromptIndexBuilder.AVAILABLE_SKILLS_CLOSE.length();
        return system.substring(start, end);
    }

    private static int findLongTermMemoryStart(String system) {
        if (StringUtils.isEmpty(system)) {
            return -1;
        }
        int guidanceStart = system.indexOf(LTM_GUIDANCE_MARKER);
        int snapshotTitleStart = system.indexOf(LTM_SNAPSHOT_TITLE);
        int snapshotStart = snapshotTitleStart;
        if (snapshotTitleStart >= 0) {
            int separatorStart = system.lastIndexOf(LTM_SEPARATOR, snapshotTitleStart);
            if (separatorStart >= 0) {
                snapshotStart = separatorStart;
            }
        }
        return firstIndex(guidanceStart, snapshotStart);
    }

    private static int firstIndex(int... candidates) {
        int result = -1;
        for (int candidate : candidates) {
            if (candidate < 0) {
                continue;
            }
            if (result < 0 || candidate < result) {
                result = candidate;
            }
        }
        return result;
    }

    private static int firstIndexAfter(int threshold, int... candidates) {
        if (threshold < 0) {
            return -1;
        }
        int result = -1;
        for (int candidate : candidates) {
            if (candidate <= threshold) {
                continue;
            }
            if (result < 0 || candidate < result) {
                result = candidate;
            }
        }
        return result;
    }

    private static String slice(String text, int start, int end) {
        if (start < 0 || end <= start) {
            return "";
        }
        return text.substring(start, end);
    }

    private static String removeBlocks(String text, String... blocks) {
        String result = text;
        for (String block : blocks) {
            if (StringUtils.isNotEmpty(block)) {
                result = result.replace(block, "");
            }
        }
        return result;
    }

    private static boolean isMetaUserContext(Message message) {
        if (message == null || message.getRole() != RoleType.USER) {
            return false;
        }
        String content = StringUtils.trimToEmpty(message.getContent());
        return content.startsWith("<session_env>")
                || content.startsWith("<system-reminder>");
    }

    private static int messageChars(Message message) {
        if (message == null) {
            return 0;
        }
        int chars = length(message.getContent()) + length(message.getReasoningContent());
        if (message.getToolCalls() != null) {
            for (ToolCall toolCall : message.getToolCalls()) {
                if (toolCall == null) {
                    continue;
                }
                chars += length(toolCall.getId()) + length(toolCall.getType());
                if (toolCall.getFunction() != null) {
                    chars += length(toolCall.getFunction().getName())
                            + length(toolCall.getFunction().getArguments());
                }
            }
        }
        return chars;
    }

    private static String content(Message message) {
        return message == null ? "" : StringUtils.defaultString(message.getContent());
    }

    private static int length(String value) {
        return value == null ? 0 : value.length();
    }
}
