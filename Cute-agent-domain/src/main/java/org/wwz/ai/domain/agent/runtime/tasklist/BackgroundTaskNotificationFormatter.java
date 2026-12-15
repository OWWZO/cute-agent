package org.wwz.ai.domain.agent.runtime.tasklist;

import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 后台任务完成通知的模型可见文本，对齐 ZCode local_agent 无文件版本。
 */
public final class BackgroundTaskNotificationFormatter {

    static final int MAX_RESULT_CHARS = 120_000;

    private BackgroundTaskNotificationFormatter() {
    }

    public static String formatBatch(List<TaskNotification> notifications) {
        if (notifications == null || notifications.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (TaskNotification notification : notifications) {
            if (notification == null) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append("\n\n");
            }
            sb.append(format(notification));
        }
        return sb.toString();
    }

    public static String format(TaskNotification notification) {
        if (notification == null) {
            return "";
        }
        String status = notificationStatus(notification.status());
        List<String> lines = new ArrayList<>();
        lines.add("<task-notification>");
        lines.add("<task-id>" + escapeXml(StringUtils.defaultIfBlank(
                notification.agentId(), notification.taskId())) + "</task-id>");
        if (StringUtils.isNotBlank(notification.parentToolUseId())) {
            lines.add("<tool-use-id>" + escapeXml(notification.parentToolUseId()) + "</tool-use-id>");
        }
        lines.add("<status>" + status + "</status>");
        lines.add("<summary>" + escapeXml(summary(notification, status)) + "</summary>");
        if (notification.result() != null) {
            lines.add("<result>" + escapeXml(notification.result()) + "</result>");
        }
        if (notification.errorMsg() != null) {
            lines.add("<error>" + escapeXml(notification.errorMsg()) + "</error>");
        }
        String usage = usage(notification);
        if (StringUtils.isNotBlank(usage)) {
            lines.add(usage);
        }
        lines.add("</task-notification>");
        return truncate(String.join("\n", lines));
    }

    private static String notificationStatus(String status) {
        if (RuntimeBackgroundTask.STATUS_COMPLETED.equals(status)) {
            return "completed";
        }
        if (RuntimeBackgroundTask.STATUS_STOPPED.equals(status)) {
            return "stopped";
        }
        return "failed";
    }

    private static String summary(TaskNotification notification, String status) {
        String agentType = StringUtils.defaultIfBlank(
                notification.agentType(), "general-purpose");
        String description = StringUtils.defaultIfBlank(
                notification.description(),
                StringUtils.defaultIfBlank(notification.agentId(), notification.taskId()));
        String summary = "Agent " + agentType + " task \"" + description + "\" " + status + ".";
        if ("failed".equals(status) && StringUtils.isNotBlank(notification.errorMsg())) {
            return summary + " " + notification.errorMsg();
        }
        return summary;
    }

    private static String usage(TaskNotification notification) {
        List<String> segments = new ArrayList<>();
        if (notification.totalTokens() != null && notification.totalTokens() >= 0) {
            segments.add("<subagent_tokens>" + notification.totalTokens() + "</subagent_tokens>");
        }
        if (notification.totalToolUseCount() != null) {
            segments.add("<tool_uses>" + notification.totalToolUseCount() + "</tool_uses>");
        }
        if (notification.totalDurationMs() != null) {
            segments.add("<duration_ms>" + notification.totalDurationMs() + "</duration_ms>");
        }
        if (segments.isEmpty()) {
            return "";
        }
        return "<usage>" + String.join("", segments) + "</usage>";
    }

    private static String truncate(String text) {
        if (text == null || text.length() <= MAX_RESULT_CHARS) {
            return text;
        }
        return text.substring(0, MAX_RESULT_CHARS) + "\n[truncated]";
    }

    static String escapeXml(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder escaped = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> escaped.append("&amp;");
                case '<' -> escaped.append("&lt;");
                case '>' -> escaped.append("&gt;");
                case '"' -> escaped.append("&quot;");
                case '\'' -> escaped.append("&apos;");
                default -> escaped.append(c);
            }
        }
        return escaped.toString();
    }
}
