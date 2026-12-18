package org.wwz.ai.infrastructure.mcp.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCapability;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpClientScope;

/**
 * MCP 服务描述对象。
 * 统一承载 SSE、STDIO、Streamable HTTP 三种协议的运行时参数。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class McpServerDescriptor {

    public static final String TRANSPORT_TYPE_SSE = "sse";
    public static final String TRANSPORT_TYPE_STDIO = "stdio";
    public static final String TRANSPORT_TYPE_STREAMABLE_HTTP = "streamable_http";

    /**
     * MCP 业务标识。
     */
    private String mcpId;

    /**
     * 配置中的原始 MCP 服务地址。
     */
    private String serverUrl;

    /**
     * 传输协议类型，支持 sse/stdio/streamable_http。
     */
    @Builder.Default
    private String transportType = TRANSPORT_TYPE_SSE;

    /**
     * 服务唯一标识，默认复用 serverUrl。
     */
    private String serverKey;

    /**
     * 服务可读名称（配置里的 mcpName），只用于展示，不参与工具名解析。
     */
    private String serverName;

    /**
     * HTTP 类协议的基础地址。
     */
    private String baseUri;

    /**
     * HTTP 类协议的端点。
     */
    private String endpoint;

    /**
     * 请求超时时间，沿用数据库配置定义。
     */
    private Integer requestTimeout;

    /** 客户端生命周期作用域。 */
    @Builder.Default
    private McpClientScope clientScope = McpClientScope.SHARED;

    /** 配置声明的必需能力。 */
    @Builder.Default
    private List<McpCapability> requiredCapabilities = new ArrayList<>();

    /** 服务失败后的冷却秒数。 */
    @Builder.Default
    private Integer cooldownSeconds = 60;

    /** 初始化握手后服务端返回的真实协议版本。 */
    private String negotiatedProtocol;

    /** 服务端 list_changed 通知回调；仅运行时使用，不参与配置比较。 */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private Runnable listChangeListener;

    /**
     * STDIO 启动命令。
     */
    private String command;

    /**
     * STDIO 启动参数。
     */
    @Builder.Default
    private List<String> args = new ArrayList<>();

    /**
     * STDIO 环境变量。
     */
    @Builder.Default
    private Map<String, String> env = new HashMap<>();

    /**
     * HTTP 类协议透传请求头。
     */
    @Builder.Default
    private Map<String, String> headers = new HashMap<>();

    /**
     * Streamable HTTP 是否启用可恢复流。
     */
    @Builder.Default
    private Boolean resumableStreams = false;

    /**
     * Streamable HTTP 是否在启动时主动建立连接。
     */
    @Builder.Default
    private Boolean openConnectionOnStartup = true;

    /**
     * 构建默认 SSE 描述对象。
     */
    public static McpServerDescriptor sse(String serverUrl) {
        return McpServerDescriptor.builder()
                .serverUrl(serverUrl)
                .serverKey(serverUrl)
                .transportType(TRANSPORT_TYPE_SSE)
                .build();
    }

    /**
     * 获取稳定的服务标识。
     */
    public String resolveServerKey() {
        if (StringUtils.isNotBlank(serverKey)) {
            return serverKey;
        }
        if (StringUtils.isNotBlank(mcpId)) {
            return mcpId;
        }
        return serverUrl;
    }
}
