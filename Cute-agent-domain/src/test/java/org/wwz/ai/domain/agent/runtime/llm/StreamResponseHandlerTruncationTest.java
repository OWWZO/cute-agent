package org.wwz.ai.domain.agent.runtime.llm;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 输出被截断时，不完整的工具调用不能被当成「模型没有调用工具」。
 */
public class StreamResponseHandlerTruncationTest {

    private final StreamResponseHandler handler = new StreamResponseHandler();

    @Test
    public void incompleteToolCallIsReportedAsTruncated() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder()
                        .id("call_x")
                        .name("workspace_write")
                        .arguments("{\"path\":\"run.py\",\"content\":\"print(1)")
                        .build()
        ), accumulators);

        StreamResponseHandler.ToolCallsBuild build = handler.buildToolCalls(accumulators, null);

        Assert.assertTrue("不完整参数不能产出可执行调用", build.toolCalls().isEmpty());
        Assert.assertEquals(List.of("workspace_write"), build.droppedToolNames());
        Assert.assertEquals("call_x", build.droppedToolCallId());
        Assert.assertTrue(build.droppedArgsLength() > 0);
    }

    @Test
    public void completeToolCallIsNotMarkedAsTruncated() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder()
                        .id("call_y")
                        .name("workspace_write")
                        .arguments("{\"path\":\"run.py\",\"content\":\"print(1)\"}")
                        .build()
        ), accumulators);

        StreamResponseHandler.ToolCallsBuild build = handler.buildToolCalls(accumulators, null);

        List<ToolCall> calls = build.toolCalls();
        Assert.assertEquals(1, calls.size());
        Assert.assertEquals("workspace_write", calls.get(0).getFunction().getName());
        Assert.assertTrue(build.droppedToolNames().isEmpty());
    }

    @Test
    public void nameLessAccumulatorIsNotCountedAsTruncation() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().arguments("{\"path\":").build()
        ), accumulators);

        StreamResponseHandler.ToolCallsBuild build = handler.buildToolCalls(accumulators, null);

        Assert.assertTrue(build.toolCalls().isEmpty());
        Assert.assertTrue("没有工具名的是无效调用，不是截断", build.droppedToolNames().isEmpty());
    }
}
