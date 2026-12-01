package org.wwz.ai.domain.agent.runtime.llm;

import org.junit.Assert;
import org.junit.Test;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

/**
 * 流式增量拼接：id-less delta 必须并回首个 delta 的累加器；前缀型合法 delta 不能被丢弃。
 */
public class StreamResponseHandlerAccumulatorTest {

    @Test
    public void timeoutStillCompletesTheStreamFuture() {
        StreamResponseHandler handler = new StreamResponseHandler();
        CompletableFuture<String> future = handler.handleStringStreamWithUsage(
                null,
                new LlmCompletionPort.StreamCall() {
                    @Override
                    public void subscribe(java.util.function.Consumer<LlmStreamEvent> onEvent,
                                          java.util.function.Consumer<Throwable> onError,
                                          Runnable onComplete) {
                    }

                    @Override
                    public void cancel() {
                    }
                },
                null,
                false,
                true,
                1
        ).thenApply(result -> result == null ? null : result.getContent());

        try {
            future.get(3, java.util.concurrent.TimeUnit.SECONDS);
            Assert.fail("超时应异常完成");
        } catch (Exception expected) {
            Assert.assertTrue(expected instanceof TimeoutException
                    || (expected.getCause() != null && expected.getCause() instanceof TimeoutException));
        }
    }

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

    @Test
    public void identitylessDeltasFollowRemainingOrderAfterIdentityHit() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().id("call-a").name("write").arguments("{\"path\":\"a").build(),
                LlmToolCall.builder().id("call-b").name("write").arguments("{\"path\":\"b").build(),
                LlmToolCall.builder().id("call-c").name("write").arguments("{\"path\":\"c").build()
        ), accumulators);

        // 第一个 delta 先按 id 命中 A，后面的匿名 delta 必须落到「剩下未用的前两个」B、C，
        // 而不是拿 chunk 里的原始下标去索引已经变短的候选列表（那会把 B、C 的顺序对调）。
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().id("call-a").arguments("-done\"}").build(),
                LlmToolCall.builder().arguments("-second\"}").build(),
                LlmToolCall.builder().arguments("-third\"}").build()
        ), accumulators);

        List<org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall> calls = accumulators.values().stream()
                .map(StreamResponseHandler.ToolCallAccumulator::toToolCall)
                .toList();
        Assert.assertEquals(3, calls.size());
        Assert.assertEquals("{\"path\":\"a-done\"}", calls.get(0).getFunction().getArguments());
        Assert.assertEquals("{\"path\":\"b-second\"}", calls.get(1).getFunction().getArguments());
        Assert.assertEquals("{\"path\":\"c-third\"}", calls.get(2).getFunction().getArguments());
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
    public void responsesItemIdKeepsSingleCallAcrossRepeatedDeltas() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().itemId("fc_1").name("Search")
                        .arguments("{\"query\":\"meta\"}").build()
        ), accumulators);
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().itemId("fc_1").name("Search")
                        .arguments("{\"query\":\"meta\"}").build()
        ), accumulators);

        Assert.assertEquals(1, accumulators.size());
        org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall call =
                accumulators.values().iterator().next().toToolCall();
        Assert.assertNotNull(call);
        Assert.assertEquals("fc_1", call.getItemId());
        Assert.assertEquals("{\"query\":\"meta\"}", call.getFunction().getArguments());
    }

    @Test
    public void itemIdWinsOverConflictingIndexAndToolCallId() {
        Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators = new LinkedHashMap<>();
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().itemId("item-a").index(0).id("call-a")
                        .name("Search").arguments("{\"q\":").build(),
                LlmToolCall.builder().itemId("item-b").index(1).id("call-b")
                        .name("Search").arguments("{\"q\":").build()
        ), accumulators);
        StreamResponseHandler.mergeToolCalls(List.of(
                LlmToolCall.builder().itemId("item-b").index(0).id("call-b")
                        .name("Search").arguments("\"b\"}").build(),
                LlmToolCall.builder().itemId("item-a").index(1).id("call-a")
                        .name("Search").arguments("\"a\"}").build()
        ), accumulators);

        Assert.assertEquals(2, accumulators.size());
        Assert.assertEquals("{\"q\":\"a\"}", accumulatorByItem(accumulators, "item-a").getFunction().getArguments());
        Assert.assertEquals("{\"q\":\"b\"}", accumulatorByItem(accumulators, "item-b").getFunction().getArguments());
    }

    private static org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall accumulatorByItem(
            Map<String, StreamResponseHandler.ToolCallAccumulator> accumulators, String itemId) {
        return accumulators.values().stream()
                .map(StreamResponseHandler.ToolCallAccumulator::toToolCall)
                .filter(call -> itemId.equals(call.getItemId()))
                .findFirst()
                .orElseThrow();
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
