package org.wwz.ai.infrastructure.mcp.client;

import io.modelcontextprotocol.client.McpAsyncClient;
import io.modelcontextprotocol.client.McpSyncClient;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Mono;

/**
 * 运行时释放必须覆盖三个客户端，否则 STDIO 子进程与 MODERN 连接会越积越多。
 */
public class McpClientRuntimeReleaseTest {

    @Test
    public void releaseClosesEveryClientAndIsIdempotent() {
        McpSyncClient syncClient = Mockito.mock(McpSyncClient.class);
        McpAsyncClient asyncClient = Mockito.mock(McpAsyncClient.class);
        io.modelcontextprotocol.modern.client.McpAsyncClient modernClient =
                Mockito.mock(io.modelcontextprotocol.modern.client.McpAsyncClient.class);
        io.modelcontextprotocol.modern.client.transport.StdioMcpClientTransport modernTransport =
                Mockito.mock(io.modelcontextprotocol.modern.client.transport.StdioMcpClientTransport.class);
        Mockito.when(asyncClient.closeGracefully()).thenReturn(Mono.empty());

        McpClientRuntime runtime = McpClientRuntime.builder()
                .syncClient(syncClient)
                .asyncClient(asyncClient)
                .modernAsyncClient(modernClient)
                .modernTransport(modernTransport)
                .build();

        runtime.release();
        runtime.release();

        Mockito.verify(syncClient, Mockito.times(1)).closeGracefully();
        Mockito.verify(asyncClient, Mockito.times(1)).closeGracefully();
        // MODERN 客户端自身没有 close，只能靠关闭它的 transport 释放子进程/连接。
        Mockito.verify(modernTransport, Mockito.times(1)).close();
        Assert.assertNull(runtime.getSyncClient());
        Assert.assertNull(runtime.getAsyncClient());
        Assert.assertNull(runtime.getModernAsyncClient());
        Assert.assertNull(runtime.getModernTransport());
    }
}
