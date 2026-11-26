package org.wwz.ai.infrastructure.mcp.client;

import io.modelcontextprotocol.client.McpAsyncClient;
import io.modelcontextprotocol.client.McpSyncClient;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.infrastructure.mcp.model.McpServerDescriptor;
import reactor.core.Disposable;

import java.util.concurrent.locks.ReentrantLock;

/**
 * MCP 客户端运行时。
 * 一个服务对应一个同步客户端；HTTP 传输同时保留独立 transport 的异步客户端。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Slf4j
public class McpClientRuntime {

    /**
     * 当前运行时关联的服务描述。
     */
    private McpServerDescriptor descriptor;

    /**
     * Java MCP 同步客户端。
     */
    @ToString.Exclude
    private McpSyncClient syncClient;

    /**
     * Java MCP 异步客户端。
     * STDIO 暂不创建第二份子进程，因此该字段允许为空。
     */
    @ToString.Exclude
    private McpAsyncClient asyncClient;

    /**
     * 新版无状态 MCP 客户端；仅用于 InputRequired / requestState 能力。
     * 经典客户端仍作为兼容发现与普通调用路径。
     */
    @ToString.Exclude
    private io.modelcontextprotocol.modern.client.McpAsyncClient modernAsyncClient;

    /**
     * MODERN 客户端持有的传输。
     * MODERN 客户端本身没有 close，释放时必须关闭它，否则 STDIO 子进程会泄漏。
     */
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private io.modelcontextprotocol.modern.client.transport.McpClientTransport modernTransport;

    /** MODERN list_changed 订阅句柄；随 runtime 一起释放。 */
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private Disposable modernSubscription;

    /** 异步客户端进度通知路由器；仅 HTTP/STDIO 异步客户端使用。 */
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private McpProgressRouter progressRouter;

    /**
     * 同一服务上的工具发现与工具执行统一串行，避免客户端复用并发异常。
     */
    @Builder.Default
    @Setter(lombok.AccessLevel.NONE)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private ReentrantLock lock = new ReentrantLock();

    public ReentrantLock getLock() {
        if (lock == null) {
            synchronized (this) {
                if (lock == null) {
                    lock = new ReentrantLock();
                }
            }
        }
        return lock;
    }

    public synchronized void releaseModernSubscription() {
        Disposable subscription = modernSubscription;
        modernSubscription = null;
        if (subscription != null && !subscription.isDisposed()) {
            subscription.dispose();
        }
    }

    /**
     * 释放整个运行时：订阅、MODERN transport、三个客户端。
     * <p>幂等：重复调用不会重复关闭，也不抛出异常。</p>
     */
    public synchronized void release() {
        releaseModernSubscription();
        io.modelcontextprotocol.modern.client.transport.McpClientTransport transport = modernTransport;
        modernTransport = null;
        modernAsyncClient = null;
        if (transport instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                // 释放失败不能让关闭流程失败，但必须留下线索，否则子进程泄漏无从排查。
                log.warn("{} mcp modern transport close failed: {}", mcpId(), e.getMessage(), e);
            }
        }
        McpSyncClient sync = syncClient;
        syncClient = null;
        if (sync != null) {
            try {
                sync.closeGracefully();
            } catch (Exception e) {
                log.warn("{} mcp sync client close failed: {}", mcpId(), e.getMessage(), e);
            }
        }
        McpAsyncClient async = asyncClient;
        asyncClient = null;
        if (async != null) {
            try {
                async.closeGracefully().block(java.time.Duration.ofSeconds(5));
            } catch (Exception e) {
                log.warn("{} mcp async client close failed: {}", mcpId(), e.getMessage(), e);
            }
        }
    }

    private String mcpId() {
        return descriptor == null ? "unknown" : descriptor.getMcpId();
    }
}
