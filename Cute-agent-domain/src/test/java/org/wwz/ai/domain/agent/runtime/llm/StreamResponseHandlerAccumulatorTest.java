package org.wwz.ai.domain.agent.runtime.llm;

import org.junit.Assert;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 流式增量拼接：id-less delta 必须并回首个 delta 的累加器；前缀型合法 delta 不能被丢弃。
 */
public class StreamResponseHandlerAccumulatorTest {

    @Test
    public void idLessDeltasMergeIntoFirstDeltaAccumulator() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().id("call_a").name("write").arguments("{\"path\":").build(),
                LlmToolCall.builder().id("call_b").name("write").arguments("{\"path\":").build()
        ), accumulators);
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().arguments("\"a.txt\"}").build(),
                LlmToolCall.builder().arguments("\"b.txt\"}").build()
        ), accumulators);

        Assert.assertEquals("id-less delta 不能新建无 name 的累加器", 2, accumulators.size());
        List<org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall> calls = accumulators.values().stream()
                .map(StreamResponseHandler.ToolCallAccumulator::toToolCall)
                .toList();
        Assert.assertEquals("call_a", calls.get(0).getId());
        Assert.assertEquals("write", calls.get(0).getFunction().getName());
        Assert.assertEquals("{\"path\":\"a.txt\"}", calls.get(0).getFunction().getArguments());
        Assert.assertEquals("call_b", calls.get(1).getId());
        Assert.assertEquals("{\"path\":\"b.txt\"}", calls.get(1).getFunction().getArguments());
    }

    @Test
    public void delayedIdDoesNotDropAccumulatedFields() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().name("write").arguments("{\"a\":").build()
        ), accumulators);
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().id("call_x").arguments("1}").build()
        ), accumulators);

        Assert.assertEquals(1, accumulators.size());
        org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall call = accumulators.values().iterator().next().toToolCall();
        Assert.assertEquals("write", call.getFunction().getName());
        Assert.assertEquals("{\"a\":1}", call.getFunction().getArguments());
        Assert.assertEquals("call_x", call.getId());
    }

    @Test
    public void interleavedProviderIndexesKeepArgumentsSeparate() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().index(0).name("read_file").arguments("{\"path\":\"a").build(),
                LlmToolCall.builder().index(1).name("read_file").arguments("{\"path\":\"b").build()
        ), accumulators);
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().index(1).arguments("\"}").build(),
                LlmToolCall.builder().index(0).arguments("\"}").build()
        ), accumulators);

        List<org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall> calls = accumulators.values().stream()
                .map(StreamResponseHandler.ToolCallAccumulator::toToolCall)
                .toList();
        Assert.assertEquals(2, calls.size());
        Assert.assertEquals("{\"path\":\"a\"}", calls.get(0).getFunction().getArguments());
        Assert.assertEquals("{\"path\":\"b\"}", calls.get(1).getFunction().getArguments());
        Assert.assertNotEquals(calls.get(0).getStreamKey(), calls.get(1).getStreamKey());
    }

    @Test
    public void sameNameParallelCallsUseProviderIndexInsteadOfChunkPosition() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().index(0).id("call-a").name("write").arguments("{\"path\":").build(),
                LlmToolCall.builder().index(1).id("call-b").name("write").arguments("{\"path\":").build()
        ), accumulators);
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().index(1).arguments("\"b\"}").build()
        ), accumulators);
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().index(0).arguments("\"a\"}").build()
        ), accumulators);

        List<org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall> calls = accumulators.values().stream()
                .map(StreamResponseHandler.ToolCallAccumulator::toToolCall)
                .toList();
        Assert.assertEquals("{\"path\":\"a\"}", calls.get(0).getFunction().getArguments());
        Assert.assertEquals("{\"path\":\"b\"}", calls.get(1).getFunction().getArguments());
    }

    @Test(expected = IllegalStateException.class)
    public void singleIdentitylessDeltaWithMultipleActiveCallsFailsClosed() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().id("call-a").name("write").arguments("{\"a\":").build(),
                LlmToolCall.builder().id("call-b").name("write").arguments("{\"b\":").build()
        ), accumulators);

        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().arguments("1}").build()
        ), accumulators);
    }

    @Test
    public void prefixLikeDeltaIsAppendedForToolArguments() {
        StreamResponseHandler.ToolCallAccumulator accumulator = new StreamResponseHandler.ToolCallAccumulator();
        accumulator.merge(LlmToolCall.builder().name("write").arguments("{\"a\":").build());
        accumulator.merge(LlmToolCall.builder().arguments("{\"").build());
        accumulator.merge(LlmToolCall.builder().arguments("x\":1}}").build());

        Assert.assertEquals("write", org.springframework.test.util.ReflectionTestUtils.getField(accumulator, "name"));
        Assert.assertEquals("{\"a\":{\"x\":1}}",
                org.springframework.test.util.ReflectionTestUtils.getField(accumulator, "arguments"));
    }

    @Test
    public void incompleteArgumentsDropToolCall() {
        StreamResponseHandler.ToolCallAccumulator accumulator = new StreamResponseHandler.ToolCallAccumulator();
        accumulator.merge(LlmToolCall.builder().id("call-cut").name("write").arguments("{\"path\":\"a.py\",").build());

        Assert.assertNull(accumulator.toToolCall("req-cut"));
    }

    @Test
    public void prefixLikeDeltaIsAppendedForReasoning() {
        StringBuilder all = new StringBuilder("abc");

        String delta = StreamResponseHandler.appendReasoningChunk(all, "ab");

        Assert.assertEquals("ab", delta);
        Assert.assertEquals("abcab", all.toString());
    }

    @Test
    public void cumulativeReasoningSnapshotStillReplaces() {
        StringBuilder all = new StringBuilder("abc");

        String delta = StreamResponseHandler.appendReasoningChunk(all, "abcd");

        Assert.assertEquals("d", delta);
        Assert.assertEquals("abcd", all.toString());
    }
}
