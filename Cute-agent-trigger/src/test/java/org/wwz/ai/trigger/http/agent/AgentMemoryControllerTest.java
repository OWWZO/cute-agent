package org.wwz.ai.trigger.http.agent;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.types.agent.user.UserRequestContext;

import java.util.Map;

/**
 * 记忆文件读取契约：编辑面不传 lines 必须全量返回，
 * 杜绝默认 200 行截断后保存丢尾；显式 lines 才按行段读。
 */
public class AgentMemoryControllerTest {

    private MemoryIndexPort port;
    private AgentMemoryController controller;

    @SuppressWarnings("unchecked")
    @Before
    public void setUp() {
        port = Mockito.mock(MemoryIndexPort.class);
        ObjectProvider<MemoryIndexPort> provider = Mockito.mock(ObjectProvider.class);
        Mockito.when(provider.getIfAvailable()).thenReturn(port);
        controller = new AgentMemoryController(provider);
        UserRequestContext.bind("user-1");
    }

    @After
    public void tearDown() {
        UserRequestContext.clear();
    }

    @Test
    public void fileWithoutLinesReturnsFullContent() {
        StringBuilder full = new StringBuilder();
        for (int i = 1; i <= 500; i++) {
            full.append("line-").append(i).append('\n');
        }
        Mockito.when(port.getFull("user-1", "MEMORY.md")).thenReturn(Map.of(
                "path", "MEMORY.md",
                "exists", true,
                "content", full.toString(),
                "total_lines", 501,
                "truncated", false));

        Map<String, Object> data = controller.file("MEMORY.md", null, null).getBody().getData();

        Assert.assertEquals(full.toString(), data.get("content"));
        Assert.assertEquals(Boolean.FALSE, data.get("truncated"));
        Mockito.verify(port, Mockito.never()).get(Mockito.anyString(), Mockito.anyString(),
                Mockito.anyInt(), Mockito.anyInt());
    }

    @Test
    public void fileWithExplicitLinesReadsSegment() {
        Mockito.when(port.get("user-1", "MEMORY.md", 201, 200)).thenReturn(Map.of(
                "path", "MEMORY.md",
                "content", "segment",
                "truncated", true));

        Map<String, Object> data = controller.file("MEMORY.md", 201, 200).getBody().getData();

        Assert.assertEquals("segment", data.get("content"));
        Mockito.verify(port, Mockito.never()).getFull(Mockito.anyString(), Mockito.anyString());
    }
}
