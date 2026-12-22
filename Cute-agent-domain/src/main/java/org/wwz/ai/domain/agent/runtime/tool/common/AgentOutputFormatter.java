package org.wwz.ai.domain.agent.runtime.tool.common;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Agent 工具 provider-facing 输出与模型文本，对齐 ZCode formatAgentOutputForModel。
 * 不生成 outputFile / canReadOutputFile；Cute 的后台状态由任务表、Inbox 与事件承载。
 */
public final class AgentOutputFormatter {

    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_ASYNC_LAUNCHED = "async_launched";

    private static final String EMPTY_OUTPUT = "(Subagent completed but returned no output.)";
    private static final String LAUNCH_END_NO_FILE =
            "Briefly tell the user what you launched and end your response. "
                    + "Do not generate any other text - agent results will arrive in a subsequent message.";

    private AgentOutputFormatter() {
    }

    public static Map<String, Object> completedData(SubAgentResult result) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", STATUS_COMPLETED);
        data.put("agentId", StringUtils.defaultString(result == null ? null : result.getAgentId()));
        data.put("agentType", StringUtils.defaultIfBlank(
                result == null ? null : result.getAgentType(),
                org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry.TYPE_GENERAL_PURPOSE));
        data.put("description", StringUtils.defaultString(result == null ? null : result.getDescription()));
        data.put("prompt", StringUtils.defaultString(result == null ? null : result.getPrompt()));
        List<Map<String, Object>> content = new ArrayList<>();
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", "text");
        block.put("text", StringUtils.defaultString(result == null ? null : result.getContent()));
        content.add(block);
        data.put("content", content);
        data.put("totalToolUseCount", result == null ? 0 : Math.max(0, result.getTotalToolUseCount()));
        data.put("totalDurationMs", result == null ? 0L : Math.max(0L, result.getTotalDurationMs()));
        if (result != null && result.getTotalTokens() != null && result.getTotalTokens() >= 0) {
            data.put("totalTokens", result.getTotalTokens());
        }
        return data;
    }

    public static Map<String, Object> backgroundData(String agentId,
                                                     String agentType,
                                                     String description,
                                                     String prompt,
                                                     String childSessionId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", STATUS_ASYNC_LAUNCHED);
        data.put("isAsync", Boolean.TRUE);
        data.put("agentId", StringUtils.defaultString(agentId));
        data.put("agentType", StringUtils.defaultIfBlank(
                agentType, org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry.TYPE_GENERAL_PURPOSE));
        data.put("description", StringUtils.defaultString(description));
        data.put("prompt", StringUtils.defaultString(prompt));
        data.put("childSessionId", StringUtils.defaultString(childSessionId));
        data.put("backgroundTaskId", StringUtils.defaultString(agentId));
        return data;
    }

    public static Map<String, Object> failedData(String status,
                                                 String errorCode,
                                                 String error) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", StringUtils.defaultIfBlank(status, "failed"));
        if (StringUtils.isNotBlank(errorCode)) {
            data.put("errorCode", errorCode);
        }
        data.put("error", StringUtils.defaultIfBlank(error, "Agent 执行失败"));
        return data;
    }

    public static String formatForModel(Map<?, ?> data) {
        if (data == null) {
            return null;
        }
        String status = text(data.get("status"));
        if (STATUS_ASYNC_LAUNCHED.equals(status)
                || Boolean.TRUE.equals(data.get("isAsync"))) {
            return formatAsyncLaunched(data);
        }
        if (STATUS_COMPLETED.equals(status)) {
            return formatCompleted(data);
        }
        return null;
    }

    private static String formatCompleted(Map<?, ?> data) {
        String childText = contentText(data.get("content"));
        String childContent = StringUtils.isNotBlank(childText) ? childText : EMPTY_OUTPUT;
        List<String> usageLines = new ArrayList<>();
        Integer totalTokens = intValue(data.get("totalTokens"));
        if (totalTokens != null) {
            usageLines.add("subagent_tokens: " + totalTokens);
        }
        usageLines.add("tool_uses: " + defaultInt(data.get("totalToolUseCount")));
        usageLines.add("duration_ms: " + defaultLong(data.get("totalDurationMs")));
        String agentId = StringUtils.defaultString(text(data.get("agentId")));
        return childContent
                + "\nagentId: " + agentId
                + " (use send_message with to: '" + agentId + "' to continue this agent)"
                + "\n<usage>" + String.join("\n", usageLines) + "</usage>";
    }

    private static String formatAsyncLaunched(Map<?, ?> data) {
        String agentId = StringUtils.defaultString(text(data.get("agentId")));
        return "Async agent launched successfully.\n"
                + "agentId: " + agentId
                + " (internal ID - do not mention to user. Use send_message with to: '"
                + agentId + "' to continue this agent.)\n"
                + "The agent is working in the background. You will be notified automatically when it completes.\n"
                + LAUNCH_END_NO_FILE;
    }

    private static String contentText(Object content) {
        if (content instanceof String text) {
            return text;
        }
        if (!(content instanceof List<?> blocks)) {
            return "";
        }
        List<String> texts = new ArrayList<>();
        for (Object block : blocks) {
            if (block instanceof Map<?, ?> map) {
                String text = text(map.get("text"));
                if (text != null) {
                    texts.add(text);
                }
            } else if (block instanceof String text) {
                texts.add(text);
            }
        }
        return String.join("\n", texts);
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Integer intValue(Object value) {
        if (value instanceof Number number) {
            return Math.max(0, number.intValue());
        }
        if (value instanceof String text && StringUtils.isNotBlank(text)) {
            try {
                return Math.max(0, Integer.parseInt(text.trim()));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static int defaultInt(Object value) {
        Integer parsed = intValue(value);
        return parsed == null ? 0 : parsed;
    }

    private static long defaultLong(Object value) {
        if (value instanceof Number number) {
            return Math.max(0L, number.longValue());
        }
        if (value instanceof String text && StringUtils.isNotBlank(text)) {
            try {
                return Math.max(0L, Long.parseLong(text.trim()));
            } catch (NumberFormatException ignored) {
                return 0L;
            }
        }
        return 0L;
    }
}
