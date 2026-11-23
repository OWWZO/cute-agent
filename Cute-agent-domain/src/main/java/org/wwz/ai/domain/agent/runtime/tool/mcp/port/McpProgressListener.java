package org.wwz.ai.domain.agent.runtime.tool.mcp.port;

import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpProgressEvent;

/**
 * MCP 运行时向工具执行管线回传进度；实现必须是非阻塞、幂等的。
 */
@FunctionalInterface
public interface McpProgressListener {

    McpProgressListener NOOP = event -> {
    };

    void onProgress(McpProgressEvent event);
}
