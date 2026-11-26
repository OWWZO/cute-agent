package org.wwz.ai.infrastructure.mcp.client;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpAsyncClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.modern.client.SubscriptionEvent;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.wwz.ai.infrastructure.mcp.model.McpServerDescriptor;
import org.wwz.ai.infrastructure.mcp.transport.McpTransportFactory;

import java.net.URI;
import java.time.Duration;

/**
 * MCP 运行时工厂。
 * 统一创建 SSE、STDIO、Streamable HTTP 三种运行时。
 */
@Slf4j
@Component
public class McpClientFactory {

    private final McpTransportFactory transportFactory = new McpTransportFactory();

    /**
     * 根据服务描述创建运行时。
     */
    public McpClientRuntime createRuntime(McpServerDescriptor descriptor) {
        if (descriptor == null) {
            throw new IllegalArgumentException("MCP server descriptor can not be null");
        }

        String transportType = StringUtils.defaultIfBlank(descriptor.getTransportType(), McpServerDescriptor.TRANSPORT_TYPE_SSE);
        descriptor.setTransportType(transportType);
        descriptor.setServerKey(descriptor.resolveServerKey());

        return switch (transportType) {
            case McpServerDescriptor.TRANSPORT_TYPE_SSE -> createSseRuntime(descriptor);
            case McpServerDescriptor.TRANSPORT_TYPE_STDIO -> createStdioRuntime(descriptor);
            case McpServerDescriptor.TRANSPORT_TYPE_STREAMABLE_HTTP -> createStreamableHttpRuntime(descriptor);
            default -> {
                log.error("不支持的 MCP 传输协议: serverKey={}, transportType={}",
                        descriptor.resolveServerKey(), transportType);
                throw new IllegalArgumentException("Unsupported MCP transport type: " + transportType);
            }
        };
    }

    /**
     * 创建 SSE 类型的 MCP 运行时。
     */
    public McpClientRuntime createSseRuntime(McpServerDescriptor descriptor) {
        try {
            URI uri = URI.create(StringUtils.trimToEmpty(descriptor.getServerUrl()));
            if (uri.getScheme() == null || uri.getAuthority() == null) {
                throw new IllegalArgumentException("Invalid SSE server url: " + descriptor.getServerUrl());
            }

            String baseUri = StringUtils.defaultIfBlank(descriptor.getBaseUri(), uri.getScheme() + "://" + uri.getAuthority());
            String endpoint = StringUtils.defaultIfBlank(descriptor.getEndpoint(), buildEndpoint(uri, "/sse"));

            descriptor.setBaseUri(baseUri);
            descriptor.setEndpoint(endpoint);
            return createHttpRuntime(descriptor,
                    transportFactory.createSseTransport(descriptor, baseUri, endpoint),
                    transportFactory.createSseTransport(descriptor, baseUri, endpoint),
                    "SSE");
        } catch (Exception e) {
            log.error("MCP SSE 客户端初始化失败: serverKey={}, serverUrl={}, reason={}",
                    descriptor.resolveServerKey(), descriptor.getServerUrl(), e.getMessage(), e);
            throw new IllegalStateException("Failed to create SSE MCP runtime for " + descriptor.getServerUrl(), e);
        }
    }

    /**
     * 创建 STDIO 类型的 MCP 运行时。
     */
    public McpClientRuntime createStdioRuntime(McpServerDescriptor descriptor) {
        McpSyncClient syncClient = null;
        McpAsyncClient asyncClient = null;
        io.modelcontextprotocol.modern.client.McpAsyncClient modernAsyncClient = null;
        io.modelcontextprotocol.modern.client.transport.McpClientTransport modernTransport = null;
        Disposable modernSubscription = null;
        try {
            if (StringUtils.isBlank(descriptor.getCommand())) {
                throw new IllegalArgumentException("Invalid STDIO command for mcpId: " + descriptor.getMcpId());
            }

            int requestTimeout = descriptor.getRequestTimeout() == null ? 180 : descriptor.getRequestTimeout();
            syncClient = McpClient.sync(
                            transportFactory.createStdioTransport(descriptor))
                    .toolsChangeConsumer(ignored -> notifyListChanged(descriptor))
                    .resourcesChangeConsumer(ignored -> notifyListChanged(descriptor))
                    .resourcesUpdateConsumer(ignored -> notifyListChanged(descriptor))
                    .promptsChangeConsumer(ignored -> notifyListChanged(descriptor))
                    .requestTimeout(Duration.ofSeconds(requestTimeout))
                    .build();

            McpSchema.InitializeResult initialization = syncClient.initialize();
            descriptor.setNegotiatedProtocol(initialization == null ? null : initialization.protocolVersion());
            McpProgressRouter progressRouter = new McpProgressRouter();
            // STDIO 的异步客户端使用独立 transport/子进程；旧服务不支持第二条会话时
            // initializeAsyncClient 会关闭该客户端并保留同步连接，不影响现有调用。
            asyncClient = initializeAsyncClient(
                    descriptor, transportFactory.createStdioTransport(descriptor), requestTimeout, progressRouter);
            modernTransport = createModernTransport(descriptor);
            modernAsyncClient = initializeModernClient(descriptor, modernTransport);
            if (modernAsyncClient == null && modernTransport != null) {
                // 客户端没建起来时 transport 不会挂到 runtime，必须当场关掉。
                closeQuietly(null, null, modernTransport, descriptor);
                modernTransport = null;
            }
            modernSubscription = subscribeModernListChanges(descriptor, modernAsyncClient);

            log.info("MCP STDIO 客户端初始化成功: serverKey={}, command={}, protocol={}",
                    descriptor.resolveServerKey(), descriptor.getCommand(), descriptor.getNegotiatedProtocol());

            return McpClientRuntime.builder()
                    .descriptor(descriptor)
                    .syncClient(syncClient)
                    .asyncClient(asyncClient)
                    .modernAsyncClient(modernAsyncClient)
                    .modernTransport(modernTransport)
                    .modernSubscription(modernSubscription)
                    .progressRouter(progressRouter)
                    .build();
        } catch (Exception e) {
            // 已经开出来的客户端与子进程必须在这里关掉，否则每次启动失败都留下一个孤儿进程。
            closeQuietly(syncClient, asyncClient, modernTransport, descriptor);
            log.error("MCP STDIO 客户端初始化失败: serverKey={}, command={}, reason={}",
                    descriptor.resolveServerKey(), descriptor.getCommand(), e.getMessage(), e);
            throw new IllegalStateException("Failed to create STDIO MCP runtime for " + descriptor.resolveServerKey(), e);
        }
    }

    /**
     * 创建 Streamable HTTP 类型的 MCP 运行时。
     */
    public McpClientRuntime createStreamableHttpRuntime(McpServerDescriptor descriptor) {
        try {
            URI uri = URI.create(StringUtils.trimToEmpty(descriptor.getServerUrl()));
            if (uri.getScheme() == null || uri.getAuthority() == null) {
                throw new IllegalArgumentException("Invalid Streamable HTTP server url: " + descriptor.getServerUrl());
            }

            String baseUri = StringUtils.defaultIfBlank(descriptor.getBaseUri(), uri.getScheme() + "://" + uri.getAuthority());
            String endpoint = StringUtils.defaultIfBlank(descriptor.getEndpoint(), buildEndpoint(uri, "/mcp"));
            boolean openConnectionOnStartup = !Boolean.FALSE.equals(descriptor.getOpenConnectionOnStartup());
            descriptor.setBaseUri(baseUri);
            descriptor.setEndpoint(endpoint);

            try {
                return createHttpRuntime(descriptor,
                        transportFactory.createStreamableHttpTransport(descriptor, openConnectionOnStartup),
                        transportFactory.createStreamableHttpTransport(descriptor, openConnectionOnStartup),
                        "Streamable HTTP");
            } catch (Exception e) {
                if (shouldFallbackToLazyConnection(descriptor, openConnectionOnStartup, e)) {
                    log.warn("MCP Streamable HTTP 预连接不兼容，降级为按需连接模式: serverKey={}, serverUrl={}",
                            descriptor.resolveServerKey(), descriptor.getServerUrl());
                    descriptor.setOpenConnectionOnStartup(false);
                    return createHttpRuntime(descriptor,
                            transportFactory.createStreamableHttpTransport(descriptor, false),
                            transportFactory.createStreamableHttpTransport(descriptor, false),
                            "Streamable HTTP");
                }
                throw e;
            }
        } catch (Exception e) {
            log.error("MCP Streamable HTTP 客户端初始化失败: serverKey={}, serverUrl={}, reason={}",
                    descriptor.resolveServerKey(), descriptor.getServerUrl(), e.getMessage(), e);
            throw new IllegalStateException("Failed to create Streamable HTTP MCP runtime for " + descriptor.getServerUrl(), e);
        }
    }

    /**
     * 统一创建 HTTP 类型运行时。
     */
    private McpClientRuntime createHttpRuntime(McpServerDescriptor descriptor,
                                               McpClientTransport syncTransport,
                                               McpClientTransport asyncTransport,
                                               String transportName) {
        int requestTimeout = descriptor.getRequestTimeout() == null ? 180 : descriptor.getRequestTimeout();
        McpSyncClient syncClient = null;
        McpAsyncClient asyncClient = null;
        io.modelcontextprotocol.modern.client.transport.McpClientTransport modernTransport = null;
        try {
            syncClient = McpClient.sync(syncTransport)
                    .toolsChangeConsumer(ignored -> notifyListChanged(descriptor))
                    .resourcesChangeConsumer(ignored -> notifyListChanged(descriptor))
                    .resourcesUpdateConsumer(ignored -> notifyListChanged(descriptor))
                    .promptsChangeConsumer(ignored -> notifyListChanged(descriptor))
                    .requestTimeout(Duration.ofMinutes(requestTimeout))
                    .build();

            McpSchema.InitializeResult initialization = syncClient.initialize();
            descriptor.setNegotiatedProtocol(initialization == null ? null : initialization.protocolVersion());
            McpProgressRouter progressRouter = new McpProgressRouter();
            asyncClient = initializeAsyncClient(descriptor, asyncTransport, requestTimeout, progressRouter);
            modernTransport = createModernTransport(descriptor);
            io.modelcontextprotocol.modern.client.McpAsyncClient modernAsyncClient =
                    initializeModernClient(descriptor, modernTransport);
            if (modernAsyncClient == null && modernTransport != null) {
                closeQuietly(null, null, modernTransport, descriptor);
                modernTransport = null;
            }
            Disposable modernSubscription = subscribeModernListChanges(descriptor, modernAsyncClient);

            log.info("MCP {} 客户端初始化成功: serverKey={}, baseUri={}, endpoint={}, protocol={}",
                    transportName, descriptor.resolveServerKey(), descriptor.getBaseUri(), descriptor.getEndpoint(),
                    descriptor.getNegotiatedProtocol());

            return McpClientRuntime.builder()
                    .descriptor(descriptor)
                    .syncClient(syncClient)
                    .asyncClient(asyncClient)
                    .modernAsyncClient(modernAsyncClient)
                    .modernTransport(modernTransport)
                    .modernSubscription(modernSubscription)
                    .progressRouter(progressRouter)
                    .build();
        } catch (RuntimeException e) {
            closeQuietly(syncClient, asyncClient, modernTransport, descriptor);
            throw e;
        }
    }

    /**
     * 异步客户端使用独立 transport；旧服务拒绝第二条会话时降级为同步模式。
     */
    private McpAsyncClient initializeAsyncClient(McpServerDescriptor descriptor,
                                                  McpClientTransport transport,
                                                  int requestTimeout,
                                                  McpProgressRouter progressRouter) {
        McpAsyncClient asyncClient = null;
        try {
            asyncClient = McpClient.async(transport)
                    .requestTimeout(Duration.ofMinutes(requestTimeout))
                    .progressConsumer(notification -> {
                        progressRouter.onProgress(
                                notification.progressToken(),
                                notification.progress(),
                                notification.total(),
                                notification.message());
                        return Mono.empty();
                    })
                    .build();
            asyncClient.initialize().block(Duration.ofMinutes(requestTimeout));
            return asyncClient;
        } catch (RuntimeException e) {
            if (asyncClient != null) {
                try {
                    asyncClient.closeGracefully().block(Duration.ofSeconds(5));
                } catch (Exception closeFailure) {
                    log.debug("关闭初始化失败的 MCP 异步客户端失败: serverKey={}, reason={}",
                            descriptor.resolveServerKey(), closeFailure.getMessage());
                }
            }
            log.warn("MCP 异步客户端初始化失败，保留同步连接: serverKey={}, reason={}",
                    descriptor.resolveServerKey(), e.getMessage());
            return null;
        }
    }

    /** 新版 MCP 的 transport 由调用方持有，失败时才能连同子进程一起关闭。 */
    private io.modelcontextprotocol.modern.client.transport.McpClientTransport createModernTransport(
            McpServerDescriptor descriptor) {
        if (descriptor == null) {
            return null;
        }
        try {
            return switch (StringUtils.defaultString(descriptor.getTransportType())) {
                case McpServerDescriptor.TRANSPORT_TYPE_STREAMABLE_HTTP ->
                        transportFactory.createModernHttpTransport(descriptor);
                case McpServerDescriptor.TRANSPORT_TYPE_STDIO ->
                        transportFactory.createModernStdioTransport(descriptor);
                default -> null;
            };
        } catch (Exception e) {
            log.debug("MCP 新版 transport 不可用，保留经典客户端: serverKey={}, reason={}",
                    descriptor.resolveServerKey(), e.getMessage());
            return null;
        }
    }

    /**
     * 新版 MCP 是可选能力：老服务不支持时保留经典客户端，不阻断启动。
     */
    private io.modelcontextprotocol.modern.client.McpAsyncClient initializeModernClient(
            McpServerDescriptor descriptor,
            io.modelcontextprotocol.modern.client.transport.McpClientTransport transport) {
        if (descriptor == null || transport == null) {
            return null;
        }
        try {
            int requestTimeout = descriptor.getRequestTimeout() == null ? 180 : descriptor.getRequestTimeout();
            return io.modelcontextprotocol.modern.client.McpClient.async(transport)
                    .callTimeout(Duration.ofSeconds(Math.max(1, requestTimeout)))
                    .build();
        } catch (Exception e) {
            log.debug("MCP 新版客户端不可用，保留经典客户端: serverKey={}, reason={}",
                    descriptor.resolveServerKey(), e.getMessage());
            return null;
        }
    }

    private Disposable subscribeModernListChanges(
            McpServerDescriptor descriptor,
            io.modelcontextprotocol.modern.client.McpAsyncClient modernAsyncClient) {
        if (descriptor == null || descriptor.getListChangeListener() == null || modernAsyncClient == null) {
            return null;
        }
        try {
            Flux<SubscriptionEvent> events = modernAsyncClient.listen()
                    .toolsChanged()
                    .promptsChanged()
                    .resourcesChanged()
                    .events();
            return subscribeModernListChangeEvents(descriptor, events);
        } catch (Exception e) {
            log.warn("MCP MODERN list_changed 订阅建立失败，保留经典客户端: serverKey={}, reason={}",
                    descriptor.resolveServerKey(), e.getMessage());
            return null;
        }
    }

    static Disposable subscribeModernListChangeEvents(
            McpServerDescriptor descriptor,
            Flux<SubscriptionEvent> events) {
        if (descriptor == null || descriptor.getListChangeListener() == null || events == null) {
            return null;
        }
        return events.subscribe(
                event -> {
                    if (isListChangedEvent(event)) {
                        notifyDescriptorListChanged(descriptor);
                    }
                },
                error -> log.warn("MCP MODERN list_changed 订阅中断，目标服务后续依靠下次访问恢复: serverKey={}, reason={}",
                        descriptor.resolveServerKey(), error.getMessage()));
    }

    private static boolean isListChangedEvent(SubscriptionEvent event) {
        return event instanceof SubscriptionEvent.ToolsListChanged
                || event instanceof SubscriptionEvent.PromptsListChanged
                || event instanceof SubscriptionEvent.ResourcesListChanged;
    }

    private static void notifyDescriptorListChanged(McpServerDescriptor descriptor) {
        Runnable listener = descriptor == null ? null : descriptor.getListChangeListener();
        if (listener == null) {
            return;
        }
        try {
            listener.run();
        } catch (RuntimeException e) {
            log.warn("MCP MODERN list_changed 刷新排队失败: serverKey={}, reason={}",
                    descriptor.resolveServerKey(), e.getMessage());
        }
    }

    private void closeQuietly(McpSyncClient syncClient,
                              McpAsyncClient asyncClient,
                              io.modelcontextprotocol.modern.client.transport.McpClientTransport modernTransport,
                              McpServerDescriptor descriptor) {
        if (modernTransport instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                log.warn("关闭初始化失败的 MCP MODERN 传输失败: serverKey={}, reason={}",
                        descriptor.resolveServerKey(), e.getMessage());
            }
        }
        if (syncClient != null) {
            try {
                syncClient.closeGracefully();
            } catch (Exception e) {
                log.warn("关闭初始化失败的 MCP 同步客户端失败: serverKey={}, reason={}",
                        descriptor.resolveServerKey(), e.getMessage());
            }
        }
        if (asyncClient != null) {
            try {
                asyncClient.closeGracefully().block(Duration.ofSeconds(5));
            } catch (Exception e) {
                log.warn("关闭初始化失败的 MCP 异步客户端失败: serverKey={}, reason={}",
                        descriptor.resolveServerKey(), e.getMessage());
            }
        }
    }

    private void notifyListChanged(McpServerDescriptor descriptor) {
        Runnable listener = descriptor == null ? null : descriptor.getListChangeListener();
        if (listener == null) {
            return;
        }
        try {
            listener.run();
        } catch (RuntimeException e) {
            log.warn("MCP list_changed 刷新排队失败: serverKey={}, reason={}",
                    descriptor.resolveServerKey(), e.getMessage());
        }
    }

    /**
     * 部分服务端会在 GET /mcp 上返回 200 + application/json 说明信息，
     * 这种实现不支持 SDK 的启动期预连接，需要自动降级为按需连接模式。
     */
    private boolean shouldFallbackToLazyConnection(McpServerDescriptor descriptor,
                                                   boolean openConnectionOnStartup,
                                                   Exception exception) {
        if (descriptor == null || !openConnectionOnStartup) {
            return false;
        }

        Throwable current = exception;
        while (current != null) {
            if (current instanceof WebClientResponseException responseException) {
                String message = StringUtils.defaultString(responseException.getMessage());
                if (responseException.getStatusCode().is2xxSuccessful() && message.contains(" from GET ")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 从完整 URL 中提取端点，保留 query 参数。
     */
    private String buildEndpoint(URI uri, String defaultEndpoint) {
        String path = StringUtils.defaultIfBlank(uri.getRawPath(), defaultEndpoint);
        String query = StringUtils.isBlank(uri.getRawQuery()) ? "" : "?" + uri.getRawQuery();
        return path + query;
    }
}
