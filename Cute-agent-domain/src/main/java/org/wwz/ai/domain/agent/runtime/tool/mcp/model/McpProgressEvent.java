package org.wwz.ai.domain.agent.runtime.tool.mcp.model;

/**
 * MCP 工具执行期间的瞬时进度事件。
 *
 * <p>该对象只用于实时 SSE 展示，不写入 ToolInvocation、Working Memory 或回放账本。</p>
 */
public record McpProgressEvent(String mcpId,
                               String toolCallId,
                               Object progressToken,
                               String message,
                               Double current,
                               Double total,
                               Double percent,
                               String toolItemId) {

    public McpProgressEvent(String mcpId,
                            String toolCallId,
                            Object progressToken,
                            String message,
                            Double current,
                            Double total,
                            Double percent) {
        this(mcpId, toolCallId, progressToken, message, current, total, percent, null);
    }

    public McpProgressEvent {
        current = current == null || current.isNaN() || current.isInfinite() ? null : current;
        total = total == null || total.isNaN() || total.isInfinite() ? null : total;
        percent = percent == null || percent.isNaN() || percent.isInfinite()
                ? calculatePercent(current, total)
                : percent;
    }

    private static Double calculatePercent(Double current, Double total) {
        if (current == null || total == null || total <= 0) {
            return null;
        }
        return Math.max(0d, Math.min(100d, current / total * 100d));
    }
}
