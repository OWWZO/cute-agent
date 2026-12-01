package org.wwz.ai.infrastructure.mcp.client;

import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpProgressEvent;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpProgressListener;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 将 MCP 异步客户端的 progress token 路由到发起本次工具调用的监听器。
 *
 * <p>同一服务可以并行执行多个工具；不能把进度挂到 runtime 的单一字段上。</p>
 */
public final class McpProgressRouter {

    private final Map<Object, Binding> bindings = new ConcurrentHashMap<>();

    public Registration register(Object token,
                                 String mcpId,
                                 String toolCallId,
                                 McpProgressListener listener) {
        return register(token, mcpId, toolCallId, null, listener);
    }

    public Registration register(Object token,
                                 String mcpId,
                                 String toolCallId,
                                 String toolItemId,
                                 McpProgressListener listener) {
        if (token == null || listener == null) {
            return Registration.NOOP;
        }
        Binding binding = new Binding(mcpId, toolCallId, toolItemId, listener);
        bindings.put(token, binding);
        return () -> bindings.remove(token, binding);
    }

    public void onProgress(Object token, Double progress, Double total, String message) {
        if (token == null) {
            return;
        }
        Binding binding = bindings.get(token);
        if (binding == null) {
            return;
        }
        try {
            binding.listener().onProgress(new McpProgressEvent(
                    binding.mcpId(),
                    binding.toolCallId(),
                    token,
                    message,
                    progress,
                    total,
                    null,
                    binding.toolItemId()));
        } catch (RuntimeException ignored) {
            // 进度展示失败不能打断 MCP 工具执行。
        }
    }

    @FunctionalInterface
    public interface Registration extends AutoCloseable {
        Registration NOOP = () -> {
        };

        @Override
        void close();
    }

    private record Binding(String mcpId, String toolCallId, String toolItemId, McpProgressListener listener) {
    }
}
