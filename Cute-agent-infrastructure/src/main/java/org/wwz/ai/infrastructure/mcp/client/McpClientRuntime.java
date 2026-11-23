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
}
