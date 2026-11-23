package org.wwz.ai.infrastructure.mcp.transport;

import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.StdioMcpClientTransport;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpClientTransport;
import org.springframework.ai.mcp.client.webflux.transport.WebClientStreamableHttpTransport;
import org.springframework.ai.mcp.client.webflux.transport.WebFluxSseClientTransport;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import org.wwz.ai.infrastructure.mcp.model.McpServerDescriptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * MCP transport 构造器。
 *
 * <p>这里集中封装 SDK transport 和 WebClient 的创建，客户端工厂只负责同步客户端生命周期。</p>
 */
public class McpTransportFactory {

    private static final McpJsonMapper MCP_JSON_MAPPER =
            new JacksonMcpJsonMapper(JsonMapper.builder().build());

    public McpClientTransport createSseTransport(McpServerDescriptor descriptor,
                                                  String baseUri,
                                                  String endpoint) {
        return WebFluxSseClientTransport.builder(buildWebClientBuilder(baseUri, descriptor))
                .sseEndpoint(endpoint)
                .jsonMapper(MCP_JSON_MAPPER)
                .build();
    }

    public StdioClientTransport createStdioTransport(McpServerDescriptor descriptor) {
        ServerParameters serverParameters = ServerParameters.builder(descriptor.getCommand())
                .args(descriptor.getArgs())
                .env(descriptor.getEnv())
                .build();
        return new StdioClientTransport(serverParameters, MCP_JSON_MAPPER);
    }

    /**
     * 新版 MCP 的 HTTP 传输。它使用完整 URL，而不是 SSE 的 baseUri + endpoint。
     */
    public io.modelcontextprotocol.modern.client.transport.McpClientTransport createModernHttpTransport(
            McpServerDescriptor descriptor) {
        return HttpClientMcpTransport.builder(descriptor.getServerUrl())
                .jsonMapper(MCP_JSON_MAPPER)
                .requestCustomizer((request, headers, context) -> {
                    if (descriptor.getHeaders() != null) {
                        descriptor.getHeaders().forEach(headers::set);
                    }
                    return Mono.empty();
                })
                .build();
    }

    /**
     * 新版 MCP 的 STDIO 传输。
     */
    public io.modelcontextprotocol.modern.client.transport.McpClientTransport createModernStdioTransport(
            McpServerDescriptor descriptor) {
        ServerParameters serverParameters = ServerParameters.builder(descriptor.getCommand())
                .args(descriptor.getArgs())
                .env(descriptor.getEnv())
                .build();
        return StdioMcpClientTransport.builder(serverParameters)
                .jsonMapper(MCP_JSON_MAPPER)
                .start();
    }

    public WebClientStreamableHttpTransport createStreamableHttpTransport(McpServerDescriptor descriptor,
                                                                            boolean openConnectionOnStartup) {
        return WebClientStreamableHttpTransport.builder(
                        buildWebClientBuilder(descriptor.getBaseUri(), descriptor))
                .endpoint(descriptor.getEndpoint())
                .jsonMapper(MCP_JSON_MAPPER)
                .resumableStreams(Boolean.TRUE.equals(descriptor.getResumableStreams()))
                .openConnectionOnStartup(openConnectionOnStartup)
                .build();
    }

    private WebClient.Builder buildWebClientBuilder(String baseUri, McpServerDescriptor descriptor) {
        WebClient.Builder builder = WebClient.builder().baseUrl(baseUri);
        if (descriptor.getHeaders() != null && !descriptor.getHeaders().isEmpty()) {
            builder.defaultHeaders(headers -> descriptor.getHeaders().forEach(headers::add));
        }
        return builder;
    }
}
