package org.wwz.ai.test.spring.ai;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.llm.LLM;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmCancelledException;
import org.wwz.ai.domain.agent.runtime.llm.LlmStreamEvent;
import org.wwz.ai.infrastructure.llm.springai.SpringAiResponseMapper;
import org.wwz.ai.domain.agent.runtime.llm.StreamResponseHandler;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayTiming;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.time.LocalDateTime;
import org.wwz.ai.domain.agent.runtime.cancel.RunControl;

/**
 * StreamResponseHandler 测试
 */
public class StreamResponseHandlerTest {

    @Test
    public void test_handleStringStreamStopsForwardingAfterStructParseMarker() throws Exception {
        StreamResponseHandler handler = new StreamResponseHandler();
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setMessageInterval("{\"llm\":\"1,2\"}");
        ReflectionTestUtils.setField(handler, "cuteConfig", cuteConfig);

        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-1")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        String fullContent = handler.handleStringStream(
                context,
                streamCall(Flux.just(
                        textChunk("先分析"),
                        textChunk("```"),
                        textChunk("json {\"function_name\":\"deep_search\"}```")
                )),
                "```json",
                true
        ).get(5, java.util.concurrent.TimeUnit.SECONDS);

        Assert.assertEquals("先分析```json {\"function_name\":\"deep_search\"}```", fullContent);
        Assert.assertTrue(printer.messages.stream().anyMatch(message -> "先分析".equals(message.message) && message.isFinal));
        Assert.assertFalse(printer.messages.stream().anyMatch(message -> String.valueOf(message.message).contains("function_name")));
    }

    @Test
    public void test_handleToolCallStreamPushesReasoningEvenWithToolCalls() throws Exception {
        StreamResponseHandler handler = new StreamResponseHandler();
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setMessageInterval("{\"llm\":\"1,1\"}");
        ReflectionTestUtils.setField(handler, "cuteConfig", cuteConfig);

        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-reasoning")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        LLM.ToolCallResponse response = handler.handleToolCallStream(
                context,
                streamCall(Flux.just(
                        reasoningChunk("先想清楚", "要查资料",
                                new AssistantMessage.ToolCall("call-r", "function", "deep_search", "{\"q\":"), null, null),
                        reasoningChunk("", "再搜",
                                new AssistantMessage.ToolCall("call-r", "function", "deep_search", "\"x\"}"), "tool_calls", 20)
                )),
                System.currentTimeMillis() - 10
        ).get(5, java.util.concurrent.TimeUnit.SECONDS);

        Assert.assertEquals("要查资料再搜", response.getReasoningContent());
        Assert.assertEquals("先想清楚", response.getContent());
        Assert.assertEquals(1, response.getToolCalls().size());
        Assert.assertTrue(printer.messages.stream().anyMatch(
                m -> "llm_reasoning".equals(m.messageType) && Boolean.TRUE.equals(m.isFinal)));
        Assert.assertTrue(printer.messages.stream().anyMatch(
                m -> "tool_thought".equals(m.messageType)));
    }

    @Test
    public void test_handleToolCallStreamCompletesRuntimeTimingAtInvocationBoundary() throws Exception {
        StreamResponseHandler handler = new StreamResponseHandler();
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setMessageInterval("{\"llm\":\"1,1\"}");
        ReflectionTestUtils.setField(handler, "cuteConfig", cuteConfig);

        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-runtime-llm-timing")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();
        ReplayTiming timing = ReplayTiming.builder()
                .startedAt(LocalDateTime.now().minusNanos(10_000_000L))
                .source(ReplayTiming.SOURCE_RUNTIME)
                .build();

        LLM.ToolCallResponse response = handler.handleToolCallStream(
                context,
                streamCall(Flux.just(toolChunk("过程文", new AssistantMessage.ToolCall(
                        "call-runtime-timing", "function", "read_file", "{}"), "tool_calls", 10))),
                System.currentTimeMillis() - 10,
                true,
                0,
                timing
        ).get(5, TimeUnit.SECONDS);

        Assert.assertNotNull(response.getTiming());
        Assert.assertEquals(ReplayTiming.SOURCE_RUNTIME, response.getTiming().getSource());
        Assert.assertNotNull(response.getTiming().getFinishedAt());
        Assert.assertNotNull(response.getTiming().getDurationMs());
        Assert.assertNotNull(response.getTiming().getFirstTokenAt());
        Assert.assertFalse(response.getTiming().getFirstTokenAt().isBefore(timing.getStartedAt()));
    }

    @Test
    public void test_handleToolCallStreamPushesContentBeforeToolCallsArrive() throws Exception {
        StreamResponseHandler handler = new StreamResponseHandler();
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setMessageInterval("{\"llm\":\"1,1\"}");
        ReflectionTestUtils.setField(handler, "cuteConfig", cuteConfig);

        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-content-first")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        // 先只有 content，后才出现 tool_call —— 过程文必须先被推送
        LLM.ToolCallResponse response = handler.handleToolCallStream(
                context,
                streamCall(Flux.just(
                        textChunk("我先说明下一步"),
                        toolChunk("", new AssistantMessage.ToolCall("call-x", "function", "read_file", "{\"path\":\"a\"}"), "tool_calls", 12)
                )),
                System.currentTimeMillis() - 10
        ).get(5, java.util.concurrent.TimeUnit.SECONDS);

        Assert.assertEquals("我先说明下一步", response.getContent());
        Assert.assertEquals(1, response.getToolCalls().size());
        Assert.assertTrue(
                "content 应在 tool_call 出现前就已推送",
                printer.messages.stream().anyMatch(
                        m -> "tool_thought".equals(m.messageType)
                                && String.valueOf(m.message).contains("我先说明下一步"))
        );
    }

    @Test
    public void test_handleToolCallStreamAggregatesArgumentsAndFinalContent() throws Exception {
        StreamResponseHandler handler = new StreamResponseHandler();
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setMessageInterval("{\"llm\":\"1,2\"}");
        ReflectionTestUtils.setField(handler, "cuteConfig", cuteConfig);

        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-2")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        LLM.ToolCallResponse response = handler.handleToolCallStream(
                context,
                streamCall(Flux.just(
                        toolChunk("先思考", new AssistantMessage.ToolCall("call-1", "function", "deep_search", "{\"query\":"), null, null),
                        toolChunk("", new AssistantMessage.ToolCall("call-1", "function", "deep_search", "\"spring ai\"}"), "tool_calls", 28)
                )),
                System.currentTimeMillis() - 10
        ).get(5, java.util.concurrent.TimeUnit.SECONDS);

        Assert.assertEquals("先思考", response.getContent());
        Assert.assertEquals("tool_calls", response.getFinishReason());
        Assert.assertEquals(Integer.valueOf(28), response.getTotalTokens());
        Assert.assertEquals(1, response.getToolCalls().size());
        Assert.assertEquals("{\"query\":\"spring ai\"}", response.getToolCalls().get(0).getFunction().getArguments());
        Assert.assertTrue(printer.messages.stream().anyMatch(message -> "先思考".equals(message.message) && message.isFinal));
    }

    @Test
    public void test_handleToolCallStreamKeepsMessageIdWhenForwardingIsDisabled() throws Exception {
        StreamResponseHandler handler = new StreamResponseHandler();
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setMessageInterval("{\"llm\":\"1,2\"}");
        ReflectionTestUtils.setField(handler, "cuteConfig", cuteConfig);

        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-3")
                .isStream(true)
                .streamMessageType("plan_thought")
                .printer(printer)
                .build();

        LLM.ToolCallResponse response = handler.handleToolCallStream(
                context,
                streamCall(Flux.just(toolChunk("先规划", new AssistantMessage.ToolCall("call-2", "function", "planning", "{\"command\":\"create\"}"), "tool_calls", 18))),
                System.currentTimeMillis() - 10,
                false
        ).get(5, java.util.concurrent.TimeUnit.SECONDS);

        Assert.assertNotNull(response.getStreamMessageId());
        Assert.assertTrue(printer.messages.isEmpty());
    }

    @Test
    public void test_shouldForwardExplicitInvocationIdToStreamResultMap() throws Exception {
        StreamResponseHandler handler = handler();
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-invocation-id")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        handler.handleToolCallStream(
                context,
                streamCall(Flux.just(toolChunk("过程文", new AssistantMessage.ToolCall(
                        "call-invocation", "function", "read_file", "{}"), "tool_calls", 10))),
                System.currentTimeMillis() - 10,
                true,
                0,
                null,
                42L
        ).get(5, TimeUnit.SECONDS);

        Assert.assertTrue(printer.messages.stream().anyMatch(message ->
                message.resultMap != null
                        && Long.valueOf(42L).equals(message.resultMap.get("llmInvocationId"))));
    }

    @Test
    public void test_handleToolCallStreamCarriesResponsesProviderState() throws Exception {
        StreamResponseHandler handler = handler();
        LLM.ToolCallResponse response = handler.handleToolCallStream(
                AgentContext.builder().requestId("req-provider-state").build(),
                eventStreamCall(Flux.just(LlmStreamEvent.builder()
                        .toolCalls(List.of(org.wwz.ai.domain.agent.runtime.llm.LlmToolCall.builder()
                                .id("call-1")
                                .type("function")
                                .name("read_file")
                                .arguments("{}")
                                .build()))
                        .providerStateJson("{\"version\":1}")
                        .build())),
                System.currentTimeMillis() - 10
        ).get(5, TimeUnit.SECONDS);

        Assert.assertEquals("{\"version\":1}", response.getProviderStateJson());
    }

    @Test
    public void test_handleToolCallStreamEmitsCumulativeToolArgumentDeltas() throws Exception {
        StreamResponseHandler handler = handler();
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-tool-delta")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        Flux<ChatResponse> stream = Flux.just(toolChunk("",
                        new AssistantMessage.ToolCall("call-d", "function", "write_file", "{\"path\":"),
                        null, null))
                .concatWith(Flux.just(toolChunk("",
                                new AssistantMessage.ToolCall("call-d", "function", "write_file", "\"a.md\"}"),
                                "tool_calls", 12))
                        .delayElements(java.time.Duration.ofMillis(80)));

        handler.handleToolCallStream(
                context,
                streamCall(stream),
                System.currentTimeMillis() - 10
        ).get(5, TimeUnit.SECONDS);

        List<Object> deltas = printer.messages.stream()
                .filter(message -> "tool_call_delta".equals(message.messageType))
                .map(message -> message.message)
                .toList();
        Assert.assertEquals(2, deltas.size());
        Map<?, ?> last = (Map<?, ?>) deltas.get(deltas.size() - 1);
        Assert.assertEquals("{\"path\":\"a.md\"}", last.get("argumentsText"));
        StringBuilder joined = new StringBuilder();
        int expectedFrom = 0;
        for (Object item : deltas) {
            Map<?, ?> delta = (Map<?, ?>) item;
            Assert.assertEquals(Boolean.FALSE, delta.get("argumentsDeltaReset"));
            Assert.assertEquals(expectedFrom,
                    ((Number) delta.get("argumentsDeltaFrom")).intValue());
            String fragment = String.valueOf(delta.get("argumentsDelta"));
            joined.append(fragment);
            expectedFrom += fragment.length();
            Assert.assertEquals(expectedFrom,
                    ((Number) delta.get("argumentsStableLength")).intValue());
        }
        Assert.assertEquals("{\"path\":\"a.md\"}", joined.toString());
        Assert.assertTrue(String.valueOf(last.get("streamToolKey")).startsWith("stream:"));
        Assert.assertEquals(Boolean.TRUE, last.get("argsStreaming"));
        Assert.assertEquals(Boolean.FALSE, last.get("truncated"));
    }

    @Test
    public void test_handleToolCallStream2000LineWriteCountsGrowToTerminal() throws Exception {
        StreamResponseHandler handler = handler();
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-tool-delta-2000")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        // 2000 行相同内容分 10 帧增量：尾部窗口文本后段完全不变，
        // 帧不能被去重冻结，计数要靠 argumentsLength/argumentsLineCount 长到终态。
        List<ChatResponse> chunks = new ArrayList<>();
        for (int chunk = 0; chunk < 10; chunk++) {
            StringBuilder arguments = new StringBuilder();
            if (chunk == 0) {
                arguments.append("{\"file_path\":\"big.ts\",\"content\":\"");
            }
            arguments.append("same line\\n".repeat(200));
            if (chunk == 9) {
                arguments.append("\"}");
            }
            chunks.add(toolChunk("", new AssistantMessage.ToolCall(
                    "call-big", "function", "workspace_write", arguments.toString()),
                    chunk == 9 ? "tool_calls" : null, chunk == 9 ? 12 : null));
        }
        Flux<ChatResponse> stream = Flux.fromIterable(chunks)
                .delayElements(java.time.Duration.ofMillis(80));

        handler.handleToolCallStream(
                context,
                streamCall(stream),
                System.currentTimeMillis() - 10
        ).get(5, TimeUnit.SECONDS);

        List<Map<?, ?>> deltas = printer.messages.stream()
                .filter(message -> "tool_call_delta".equals(message.messageType))
                .<Map<?, ?>>map(message -> (Map<?, ?>) message.message)
                .toList();
        Assert.assertEquals(10, deltas.size());
        int previousLength = 0;
        for (int i = 0; i < deltas.size(); i++) {
            Map<?, ?> delta = deltas.get(i);
            String text = String.valueOf(delta.get("argumentsText"));
            Assert.assertTrue("单帧预览必须有界: " + text.length(), text.length() <= 4096);
            int length = ((Number) delta.get("argumentsLength")).intValue();
            Assert.assertTrue(length > previousLength);
            previousLength = length;
            Assert.assertEquals(200 * (i + 1),
                    ((Number) delta.get("argumentsLineCount")).intValue());
            Assert.assertEquals(i > 0, delta.get("truncated"));
        }
        Map<?, ?> last = deltas.get(deltas.size() - 1);
        Assert.assertEquals(2000, ((Number) last.get("argumentsLineCount")).intValue());
        Assert.assertEquals(20000, ((Number) last.get("argumentsBodyLength")).intValue());
        Assert.assertTrue(String.valueOf(last.get("argumentsText"))
                .startsWith("{\"file_path\":\"big.ts\""));
    }

    @Test
    public void test_handleToolCallStreamEmitsCumulativeDeltasForResponsesEvents() throws Exception {
        StreamResponseHandler handler = handler();
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-responses-tool-delta")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        Flux<LlmStreamEvent> stream = Flux.just(
                        LlmStreamEvent.builder()
                                .toolCalls(List.of(org.wwz.ai.domain.agent.runtime.llm.LlmToolCall.builder()
                                        .id("call-responses")
                                        .type("function")
                                        .name("read_file")
                                        .arguments("{\"path\":")
                                        .build()))
                                .build())
                .concatWith(Flux.just(LlmStreamEvent.builder()
                                        .toolCalls(List.of(org.wwz.ai.domain.agent.runtime.llm.LlmToolCall.builder()
                                                .id("call-responses")
                                                .type("function")
                                                .name("read_file")
                                                .arguments("{\"path\":\"notes.md\"}")
                                                .build()))
                                        .build())
                        .delayElements(java.time.Duration.ofMillis(80)));

        handler.handleToolCallStream(
                context,
                eventStreamCall(stream),
                System.currentTimeMillis() - 10
        ).get(5, TimeUnit.SECONDS);

        List<Object> deltas = printer.messages.stream()
                .filter(message -> "tool_call_delta".equals(message.messageType))
                .map(message -> message.message)
                .toList();
        Assert.assertEquals(2, deltas.size());
        Map<?, ?> first = (Map<?, ?>) deltas.get(0);
        Map<?, ?> last = (Map<?, ?>) deltas.get(deltas.size() - 1);
        Assert.assertEquals("call-responses", first.get("toolCallId"));
        Assert.assertEquals("{\"path\":\"notes.md\"}",
                last.get("argumentsText"));
        Assert.assertEquals(Boolean.TRUE, last.get("argsStreaming"));
    }

    @Test
    public void test_handleToolCallStreamKeepsInterleavedChatCompletionArgumentsSeparate() throws Exception {
        StreamResponseHandler handler = handler();
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-chat-interleaved")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        Flux<ChatResponse> stream = Flux.just(
                        toolCallsChunk(List.of(
                                new AssistantMessage.ToolCall("call-a", "function", "write_file", "{\"path\":\"a"),
                                new AssistantMessage.ToolCall("call-b", "function", "write_file", "{\"path\":\"b")
                        )),
                        toolCallsChunk(List.of(
                                new AssistantMessage.ToolCall("call-b", "function", "write_file", "\"}"),
                                new AssistantMessage.ToolCall("call-a", "function", "write_file", "\"}")
                        )))
                .delayElements(java.time.Duration.ofMillis(80));

        LLM.ToolCallResponse response = handler.handleToolCallStream(
                context,
                streamCall(stream),
                System.currentTimeMillis() - 10
        ).get(5, TimeUnit.SECONDS);

        Assert.assertEquals(2, response.getToolCalls().size());
        Map<String, String> argumentsById = response.getToolCalls().stream()
                .collect(java.util.stream.Collectors.toMap(
                        org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall::getId,
                        call -> call.getFunction().getArguments()));
        Assert.assertEquals("{\"path\":\"a\"}", argumentsById.get("call-a"));
        Assert.assertEquals("{\"path\":\"b\"}", argumentsById.get("call-b"));
        Map<String, Object> deltaByA = lastDeltaForTool(printer, "call-a");
        Map<String, Object> deltaByB = lastDeltaForTool(printer, "call-b");
        Assert.assertNotEquals(deltaByA.get("streamToolKey"), deltaByB.get("streamToolKey"));
    }

    @Test
    public void test_handleToolCallStreamKeepsInterleavedResponsesIndexesSeparate() throws Exception {
        StreamResponseHandler handler = handler();
        Flux<LlmStreamEvent> stream = Flux.just(
                        LlmStreamEvent.builder()
                                .toolCalls(List.of(
                                        org.wwz.ai.domain.agent.runtime.llm.LlmToolCall.builder()
                                                .index(0).name("read_file").arguments("{\"path\":\"a").build(),
                                        org.wwz.ai.domain.agent.runtime.llm.LlmToolCall.builder()
                                                .index(1).name("read_file").arguments("{\"path\":\"b").build()))
                                .build(),
                        LlmStreamEvent.builder()
                                .toolCalls(List.of(
                                        org.wwz.ai.domain.agent.runtime.llm.LlmToolCall.builder()
                                                .index(1).arguments("\"}").build(),
                                        org.wwz.ai.domain.agent.runtime.llm.LlmToolCall.builder()
                                                .index(0).arguments("\"}").build()))
                                .build())
                .delayElements(java.time.Duration.ofMillis(80));

        LLM.ToolCallResponse response = handler.handleToolCallStream(
                AgentContext.builder().requestId("req-responses-interleaved").build(),
                eventStreamCall(stream),
                System.currentTimeMillis() - 10
        ).get(5, TimeUnit.SECONDS);

        Assert.assertEquals(2, response.getToolCalls().size());
        Assert.assertEquals("{\"path\":\"a\"}", response.getToolCalls().get(0).getFunction().getArguments());
        Assert.assertEquals("{\"path\":\"b\"}", response.getToolCalls().get(1).getFunction().getArguments());
        Assert.assertNotEquals(
                response.getToolCalls().get(0).getStreamKey(),
                response.getToolCalls().get(1).getStreamKey());
    }

    @Test
    public void test_springAiStreamMapperPreservesBlankDeltaIdentity() {
        SpringAiResponseMapper mapper = new SpringAiResponseMapper();
        ChatResponse chunk = toolCallsChunk(List.of(
                new AssistantMessage.ToolCall("", "function", "", "{\"path\":")
        ));

        LlmStreamEvent event = mapper.toStreamEvent(chunk);

        Assert.assertEquals(1, event.getToolCalls().size());
        Assert.assertNull(event.getToolCalls().get(0).getId());
        Assert.assertTrue(event.getToolCalls().get(0).getName() == null
                || event.getToolCalls().get(0).getName().isBlank());
        Assert.assertEquals("{\"path\":", event.getToolCalls().get(0).getArguments());
    }

    @Test
    public void test_handleToolCallStreamTimeoutDisposesAndIgnoresLateChunks() throws Exception {
        StreamResponseHandler handler = new StreamResponseHandler();
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setMessageInterval("{\"llm\":\"1,1\"}");
        ReflectionTestUtils.setField(handler, "cuteConfig", cuteConfig);

        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-timeout")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicReference<FluxSink<ChatResponse>> sinkRef = new AtomicReference<>();
        Flux<ChatResponse> flux = Flux.create(emitter -> {
            sinkRef.set(emitter);
            emitter.onDispose(() -> cancelled.set(true));
        }, FluxSink.OverflowStrategy.BUFFER);
        CompletableFuture<LLM.ToolCallResponse> future = handler.handleToolCallStream(
                context,
                streamCall(flux),
                System.currentTimeMillis(),
                true,
                1
        );

        try {
            future.get(3, TimeUnit.SECONDS);
            Assert.fail("expected timeout");
        } catch (ExecutionException e) {
            Assert.assertTrue(e.getCause() instanceof TimeoutException);
        }
        awaitCancelled(cancelled);
        Assert.assertTrue(future.isCompletedExceptionally());

        FluxSink<ChatResponse> sink = sinkRef.get();
        if (sink != null) {
            try {
                sink.next(textChunk("late-chunk"));
                sink.complete();
            } catch (Exception ignored) {
            }
        }
        Thread.sleep(200);
        Assert.assertTrue(printer.messages.stream().noneMatch(
                message -> String.valueOf(message.message).contains("late-chunk")));
        Assert.assertTrue(future.isCompletedExceptionally());
    }

    @Test
    public void test_handleStringStreamTimeoutDisposesAndIgnoresLateChunks() throws Exception {
        StreamResponseHandler handler = new StreamResponseHandler();
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setMessageInterval("{\"llm\":\"1,1\"}");
        ReflectionTestUtils.setField(handler, "cuteConfig", cuteConfig);

        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-string-timeout")
                .isStream(true)
                .streamMessageType("tool_thought")
                .printer(printer)
                .build();

        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicReference<FluxSink<ChatResponse>> sinkRef = new AtomicReference<>();
        Flux<ChatResponse> flux = Flux.create(emitter -> {
            sinkRef.set(emitter);
            emitter.onDispose(() -> cancelled.set(true));
        }, FluxSink.OverflowStrategy.BUFFER);
        CompletableFuture<StreamResponseHandler.StringStreamResult> future = handler.handleStringStreamWithUsage(
                context,
                streamCall(flux),
                null,
                false,
                true,
                1
        );

        try {
            future.get(3, TimeUnit.SECONDS);
            Assert.fail("expected timeout");
        } catch (ExecutionException e) {
            Assert.assertTrue(e.getCause() instanceof TimeoutException);
        }
        awaitCancelled(cancelled);

        FluxSink<ChatResponse> sink = sinkRef.get();
        if (sink != null) {
            try {
                sink.next(textChunk("late-string"));
                sink.complete();
            } catch (Exception ignored) {
            }
        }
        Thread.sleep(200);
        Assert.assertTrue(printer.messages.stream().noneMatch(
                message -> String.valueOf(message.message).contains("late-string")));
        Assert.assertTrue(future.isCompletedExceptionally());
    }

    @Test
    public void test_stopBeforeSubscribeDoesNotOpenStream() throws Exception {
        StreamResponseHandler handler = handler();
        RunCancellation cancellation = new RunCancellation();
        cancellation.cancel(RunCancellation.REASON_USER_STOP);
        AtomicInteger subscribed = new AtomicInteger();
        AgentContext context = AgentContext.builder()
                .requestId("req-stop-before-llm")
                .control(new RunControl().withCancellation(cancellation))
                .build();

        try {
            handler.handleStringStreamWithUsage(
                    context,
                    streamCall(Flux.<ChatResponse>never().doOnSubscribe(subscription -> subscribed.incrementAndGet())),
                    null,
                    false,
                    false,
                    0
            ).get(1, TimeUnit.SECONDS);
            Assert.fail("expected cancellation");
        } catch (ExecutionException e) {
            Assert.assertTrue(e.getCause() instanceof LlmCancelledException);
        } catch (LlmCancelledException expected) {
            Assert.assertTrue(expected.getMessage().contains("user_stop"));
        }
        Assert.assertEquals(0, subscribed.get());
    }

    @Test
    public void test_stopDuringIdleStreamDisposesAndKeepsPartialText() throws Exception {
        StreamResponseHandler handler = handler();
        RunCancellation cancellation = new RunCancellation();
        AtomicBoolean disposed = new AtomicBoolean(false);
        AgentContext context = AgentContext.builder()
                .requestId("req-stop-during-llm")
                .isStream(true)
                .streamMessageType("tool_thought")
                .control(new RunControl().withCancellation(cancellation))
                .build();
        Flux<ChatResponse> flux = Flux.concat(
                Flux.just(textChunk("partial answer")),
                Flux.create(sink -> sink.onDispose(() -> disposed.set(true)))
        );

        CompletableFuture<StreamResponseHandler.StringStreamResult> future = handler.handleStringStreamWithUsage(
                context, streamCall(flux), null, false, false, 0);
        cancellation.cancel(RunCancellation.REASON_USER_STOP);

        try {
            future.get(1, TimeUnit.SECONDS);
            Assert.fail("expected cancellation");
        } catch (ExecutionException e) {
            Assert.assertEquals("partial answer",
                    ((LlmCancelledException) e.getCause()).getPartialContent());
        } catch (LlmCancelledException expected) {
            Assert.assertEquals("partial answer", expected.getPartialContent());
        }
        Assert.assertTrue("停止后应立刻断开上游流", disposed.get());
    }

    private StreamResponseHandler handler() {
        StreamResponseHandler handler = new StreamResponseHandler();
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setMessageInterval("{\"llm\":\"1,1\"}");
        ReflectionTestUtils.setField(handler, "cuteConfig", cuteConfig);
        return handler;
    }

    private LlmCompletionPort.StreamCall streamCall(Flux<ChatResponse> source) {
        SpringAiResponseMapper mapper = new SpringAiResponseMapper();
        AtomicReference<Disposable> subscription = new AtomicReference<>();
        return new LlmCompletionPort.StreamCall() {
            @Override
            public void subscribe(java.util.function.Consumer<LlmStreamEvent> onEvent,
                                  java.util.function.Consumer<Throwable> onError,
                                  Runnable onComplete) {
                subscription.set(source.subscribe(response -> onEvent.accept(mapper.toStreamEvent(response)),
                        onError, onComplete));
            }

            @Override
            public void cancel() {
                Disposable active = subscription.getAndSet(null);
                if (active != null && !active.isDisposed()) {
                    active.dispose();
                }
            }
        };
    }

    private LlmCompletionPort.StreamCall eventStreamCall(Flux<LlmStreamEvent> source) {
        AtomicReference<Disposable> subscription = new AtomicReference<>();
        return new LlmCompletionPort.StreamCall() {
            @Override
            public void subscribe(java.util.function.Consumer<LlmStreamEvent> onEvent,
                                  java.util.function.Consumer<Throwable> onError,
                                  Runnable onComplete) {
                subscription.set(source.subscribe(onEvent, onError, onComplete));
            }

            @Override
            public void cancel() {
                Disposable active = subscription.getAndSet(null);
                if (active != null && !active.isDisposed()) {
                    active.dispose();
                }
            }
        };
    }

    private static void awaitCancelled(AtomicBoolean cancelled) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 1000L;
        while (!cancelled.get() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        Assert.assertTrue(cancelled.get());
    }

    private ChatResponse textChunk(String content) {
        AssistantMessage assistantMessage = AssistantMessage.builder()
                .content(content)
                .properties(java.util.Map.of())
                .build();
        return new ChatResponse(List.of(new Generation(assistantMessage)));
    }

    private ChatResponse reasoningChunk(String content,
                                        String reasoning,
                                        AssistantMessage.ToolCall toolCall,
                                        String finishReason,
                                        Integer totalTokens) {
        java.util.Map<String, Object> props = new java.util.LinkedHashMap<>();
        if (reasoning != null && !reasoning.isBlank()) {
            props.put("reasoningContent", reasoning);
        }
        AssistantMessage.Builder builder = AssistantMessage.builder()
                .content(content == null ? "" : content)
                .properties(props);
        if (toolCall != null) {
            builder.toolCalls(List.of(toolCall));
        }
        AssistantMessage assistantMessage = builder.build();
        if (finishReason == null && totalTokens == null) {
            return new ChatResponse(List.of(new Generation(assistantMessage)));
        }
        ChatGenerationMetadata generationMetadata = ChatGenerationMetadata.builder()
                .finishReason(finishReason)
                .build();
        if (totalTokens == null) {
            return new ChatResponse(List.of(new Generation(assistantMessage, generationMetadata)));
        }
        ChatResponseMetadata responseMetadata = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(10, totalTokens - 10, totalTokens))
                .build();
        return new ChatResponse(List.of(new Generation(assistantMessage, generationMetadata)), responseMetadata);
    }

    private ChatResponse toolChunk(String content,
                                   AssistantMessage.ToolCall toolCall,
                                   String finishReason,
                                   Integer totalTokens) {
        return reasoningChunk(content, null, toolCall, finishReason, totalTokens);
    }

    private ChatResponse toolCallsChunk(List<AssistantMessage.ToolCall> toolCalls) {
        AssistantMessage assistantMessage = AssistantMessage.builder()
                .content("")
                .properties(Map.of())
                .toolCalls(toolCalls)
                .build();
        return new ChatResponse(List.of(new Generation(assistantMessage)));
    }

    private static Map<String, Object> lastDeltaForTool(RecordingPrinter printer, String toolCallId) {
        return printer.messages.stream()
                .filter(message -> "tool_call_delta".equals(message.messageType))
                .map(message -> (Map<?, ?>) message.message)
                .filter(payload -> toolCallId.equals(payload.get("toolCallId")))
                .reduce((first, second) -> second)
                .map(payload -> {
                    Map<String, Object> copied = new java.util.LinkedHashMap<>();
                    payload.forEach((key, value) -> copied.put(String.valueOf(key), value));
                    return copied;
                })
                .orElseThrow();
    }

    private static class RecordingPrinter implements Printer {
        private final List<PrinterMessage> messages = new ArrayList<>();

        @Override
        public void send(String messageId, String messageType, Object message, String digitalEmployee, Boolean isFinal) {
            messages.add(new PrinterMessage(messageId, messageType, message, null, isFinal));
        }

        @Override
        public void send(String messageId, String messageType, Object message, Map<String, Object> extraResultMap, String digitalEmployee, Boolean isFinal) {
            messages.add(new PrinterMessage(messageId, messageType, message, extraResultMap, isFinal));
        }

        @Override
        public void send(String messageType, Object message) {
            messages.add(new PrinterMessage(null, messageType, message, null, true));
        }

        @Override
        public void send(String messageType, Object message, String digitalEmployee) {
            messages.add(new PrinterMessage(null, messageType, message, null, true));
        }

        @Override
        public void send(String messageId, String messageType, Object message, Boolean isFinal) {
            messages.add(new PrinterMessage(messageId, messageType, message, null, isFinal));
        }

        @Override
        public void sendWithResultMap(String messageId, String messageType, Object message, Map<String, Object> extraResultMap, Boolean isFinal) {
            messages.add(new PrinterMessage(messageId, messageType, message, extraResultMap, isFinal));
        }

        @Override
        public void sendWithResultMap(String messageType, Object message, Map<String, Object> extraResultMap) {
            messages.add(new PrinterMessage(null, messageType, message, extraResultMap, true));
        }

        @Override
        public void close() {
        }

        @Override
        public void updateAgentType(AgentType agentType) {
        }
    }

    private record PrinterMessage(String messageId,
                                  String messageType,
                                  Object message,
                                  Map<String, Object> resultMap,
                                  Boolean isFinal) {
    }
}
