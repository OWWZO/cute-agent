package org.wwz.ai.domain.agent.runtime.llm;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayTiming;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.util.StringUtil;

import jakarta.annotation.Resource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 处理 Domain LLM stream event 的流式响应聚合器。
 * <p>
 * 供应商流对象已经在 LlmCompletionPort 之后被转换为纯 Java 事件；本类只保留
 * 增量推送、工具调用聚合、超时和取消语义。
 */
@Slf4j
public class StreamResponseHandler {

    @Resource
    private CuteConfig cuteConfig;

    public CompletableFuture<String> handleStringStream(AgentContext context,
                                                         LlmCompletionPort.StreamCall streamCall) {
        return handleStringStream(context, streamCall, null, false, true);
    }

    public CompletableFuture<String> handleStringStream(AgentContext context,
                                                         LlmCompletionPort.StreamCall streamCall,
                                                         String hiddenStartMarker,
                                                         boolean emitFinalSnapshot) {
        return handleStringStream(context, streamCall, hiddenStartMarker, emitFinalSnapshot, true);
    }

    public CompletableFuture<String> handleStringStream(AgentContext context,
                                                         LlmCompletionPort.StreamCall streamCall,
                                                         String hiddenStartMarker,
                                                         boolean emitFinalSnapshot,
                                                         boolean pushToClient) {
        return handleStringStreamWithUsage(context, streamCall, hiddenStartMarker, emitFinalSnapshot, pushToClient)
                .thenApply(result -> result == null ? null : result.getContent());
    }

    public CompletableFuture<StringStreamResult> handleStringStreamWithUsage(AgentContext context,
                                                                               LlmCompletionPort.StreamCall streamCall,
                                                                               String hiddenStartMarker,
                                                                               boolean emitFinalSnapshot,
                                                                               boolean pushToClient) {
        return handleStringStreamWithUsage(context, streamCall, hiddenStartMarker, emitFinalSnapshot,
                pushToClient, 0, null);
    }

    public CompletableFuture<StringStreamResult> handleStringStreamWithUsage(AgentContext context,
                                                                               LlmCompletionPort.StreamCall streamCall,
                                                                               String hiddenStartMarker,
                                                                               boolean emitFinalSnapshot,
                                                                               boolean pushToClient,
                                                                               int timeoutSeconds) {
        return handleStringStreamWithUsage(context, streamCall, hiddenStartMarker, emitFinalSnapshot,
                pushToClient, timeoutSeconds, null);
    }

    @Deprecated
    public CompletableFuture<StringStreamResult> handleStringStreamWithUsage(AgentContext context,
                                                                               LlmCompletionPort.StreamCall streamCall,
                                                                               String hiddenStartMarker,
                                                                               boolean emitFinalSnapshot,
                                                                               boolean pushToClient,
                                                                               int timeoutSeconds,
                                                                               ReplayTiming runtimeTiming) {
        return handleStringStreamWithUsage(context, streamCall, hiddenStartMarker, emitFinalSnapshot,
                pushToClient, timeoutSeconds, runtimeTiming, null, null);
    }

    public CompletableFuture<StringStreamResult> handleStringStreamWithUsage(AgentContext context,
                                                                               LlmCompletionPort.StreamCall streamCall,
                                                                               String hiddenStartMarker,
                                                                               boolean emitFinalSnapshot,
                                                                               boolean pushToClient,
                                                                               int timeoutSeconds,
                                                                               ReplayTiming runtimeTiming,
                                                                               Long llmInvocationId) {
        return handleStringStreamWithUsage(context, streamCall, hiddenStartMarker, emitFinalSnapshot,
                pushToClient, timeoutSeconds, runtimeTiming, llmInvocationId, null);
    }

    public CompletableFuture<StringStreamResult> handleStringStreamWithUsage(
            AgentContext context,
            LlmCompletionPort.StreamCall streamCall,
            String hiddenStartMarker,
            boolean emitFinalSnapshot,
            boolean pushToClient,
            int timeoutSeconds,
            ReplayTiming runtimeTiming,
            Long llmInvocationId,
            ReplayTiming.CurrentLlmDiagnostics diagnostics) {
        if (context != null && context.isRunCancelled()) {
            return failedFuture(new LlmCancelledException(context.getRunCancelReason(), null));
        }
        if (streamCall == null) {
            return failedFuture(new IllegalArgumentException("LLM stream call must not be null"));
        }

        CompletableFuture<StringStreamResult> future = new CompletableFuture<>();
        StringBuilder allContent = new StringBuilder();
        StringBuilder streamBuffer = new StringBuilder();
        // 供应商模板标记必须在进入累积正文前就过滤：ledger、直播帧和终帧快照
        // 都读这份 allContent，事后再清洗会留下已被前端渲染过的脏增量。
        LlmControlTagSanitizer.StreamingFilter contentFilter = new LlmControlTagSanitizer.StreamingFilter();
        String messageId = canAllocateStreamMessageId(context) ? StringUtil.getUUID() : null;
        int[] intervals = resolveIntervals();
        int[] tokenIndex = new int[]{1};
        int[] emittedLength = new int[]{0};
        int[] hiddenMarkerIndex = new int[]{-1};
        LlmUsageSnapshot[] usageHolder = new LlmUsageSnapshot[]{LlmUsageSnapshot.empty()};
        String[] providerStateJson = new String[1];

        // partial 只在取消时读取：按需从缓冲区生成快照，避免每个 chunk 都 toString 一遍（O(n²)）。
        java.util.function.Supplier<String> partialContent = () -> snapshotPartial(allContent, hiddenStartMarker);
        try {
            streamCall.subscribe(event -> {
                try {
                    if (abortIfInactive(context, future, streamCall, partialContent)) {
                        return;
                    }
                    usageHolder[0] = usageHolder[0].mergeLatest(
                            LlmUsageSnapshot.resolve(event == null ? null : event.getUsage()));
                    if (event != null && StringUtils.isNotBlank(event.getProviderStateJson())) {
                        providerStateJson[0] = event.getProviderStateJson();
                    }
                    String chunkContent = ReasoningContentExtractor.extractDeltaContent(event);
                    if (StringUtils.isBlank(chunkContent)) {
                        return;
                    }
                    chunkContent = contentFilter.append(chunkContent);
                    if (StringUtils.isEmpty(chunkContent)) {
                        return;
                    }
                    if (diagnostics != null) {
                        diagnostics.noteChunk();
                    }
                    if (runtimeTiming != null) {
                        runtimeTiming.markFirstToken();
                    }
                    boolean emitted = appendVisibleContent(allContent, chunkContent, hiddenStartMarker,
                            hiddenMarkerIndex, streamBuffer, emittedLength, pushToClient && messageId != null);
                    if (emitted) {
                        if (shouldFlush(tokenIndex[0], intervals[0], intervals[1])) {
                            sendStreamEvent(context, messageId, context.getStreamMessageType(),
                                    streamBuffer.toString(), runtimeTiming, false, llmInvocationId);
                            streamBuffer.setLength(0);
                        }
                        tokenIndex[0]++;
                    }
                } catch (Exception e) {
                    future.completeExceptionally(e);
                    streamCall.cancel();
                }
            }, error -> {
                if (context != null && context.isRunCancelled()) {
                    abortStream(context, future, streamCall, partialContent);
                    return;
                }
                completeExceptionallyIfActive(future, error);
            }, () -> {
                try {
                    if (abortIfInactive(context, future, streamCall, partialContent)) {
                        return;
                    }
                    if (pushToClient && messageId != null && streamBuffer.length() > 0) {
                        sendStreamEvent(context, messageId, context.getStreamMessageType(),
                                streamBuffer.toString(), runtimeTiming, false, llmInvocationId);
                    }
                    String tail = contentFilter.finish();
                    if (StringUtils.isNotEmpty(tail)) {
                        appendVisibleContent(allContent, tail, hiddenStartMarker,
                                hiddenMarkerIndex, streamBuffer, emittedLength, pushToClient && messageId != null);
                    }
                    if (pushToClient && messageId != null && streamBuffer.length() > 0) {
                        // 收尾放出的尾巴也要及时推送，否则只等终帧快照会让正文“跳变”。
                        sendStreamEvent(context, messageId, context.getStreamMessageType(),
                                streamBuffer.toString(), runtimeTiming, false, llmInvocationId);
                        streamBuffer.setLength(0);
                    }
                    if (pushToClient && messageId != null && emitFinalSnapshot) {
                        String visibleFinalContent = extractVisibleContent(allContent.toString(), hiddenStartMarker).trim();
                        if (StringUtils.isNotBlank(visibleFinalContent)) {
                            completeRuntimeTiming(runtimeTiming);
                            sendStreamEvent(context, messageId, context.getStreamMessageType(),
                                    visibleFinalContent, runtimeTiming, true, llmInvocationId);
                        }
                    }
                    completeRuntimeTiming(runtimeTiming);
                    if (diagnostics != null) {
                        diagnostics.markStreamCompleted();
                    }
                    String finalContent = allContent.toString().trim();
                    if (finalContent.isEmpty()) {
                        future.completeExceptionally(new IllegalArgumentException("Empty response from streaming LLM"));
                    } else {
                        future.complete(new StringStreamResult(finalContent, usageHolder[0], providerStateJson[0]));
                    }
                } catch (Exception e) {
                    future.completeExceptionally(e);
                }
            });
        } catch (Exception e) {
            future.completeExceptionally(e);
        }
        armStream(context, future, streamCall, partialContent, timeoutSeconds);
        return future;
    }

    public CompletableFuture<LLM.ToolCallResponse> handleToolCallStream(AgentContext context,
                                                                         LlmCompletionPort.StreamCall streamCall,
                                                                         long startTimeMs) {
        return handleToolCallStream(context, streamCall, startTimeMs, true);
    }

    public CompletableFuture<LLM.ToolCallResponse> handleToolCallStream(AgentContext context,
                                                                         LlmCompletionPort.StreamCall streamCall,
                                                                         long startTimeMs,
                                                                         boolean pushToClient) {
        return handleToolCallStream(context, streamCall, startTimeMs, pushToClient, 0, null);
    }

    public CompletableFuture<LLM.ToolCallResponse> handleToolCallStream(AgentContext context,
                                                                         LlmCompletionPort.StreamCall streamCall,
                                                                         long startTimeMs,
                                                                         boolean pushToClient,
                                                                         int timeoutSeconds) {
        return handleToolCallStream(context, streamCall, startTimeMs, pushToClient, timeoutSeconds, null);
    }

    @Deprecated
    public CompletableFuture<LLM.ToolCallResponse> handleToolCallStream(AgentContext context,
                                                                          LlmCompletionPort.StreamCall streamCall,
                                                                          long startTimeMs,
                                                                          boolean pushToClient,
                                                                          int timeoutSeconds,
                                                                          ReplayTiming runtimeTiming) {
        return handleToolCallStream(context, streamCall, startTimeMs, pushToClient, timeoutSeconds,
                runtimeTiming, null, null);
    }

    public CompletableFuture<LLM.ToolCallResponse> handleToolCallStream(AgentContext context,
                                                                          LlmCompletionPort.StreamCall streamCall,
                                                                          long startTimeMs,
                                                                          boolean pushToClient,
                                                                          int timeoutSeconds,
                                                                          ReplayTiming runtimeTiming,
                                                                          Long llmInvocationId) {
        return handleToolCallStream(context, streamCall, startTimeMs, pushToClient, timeoutSeconds,
                runtimeTiming, llmInvocationId, null);
    }

    public CompletableFuture<LLM.ToolCallResponse> handleToolCallStream(
            AgentContext context,
            LlmCompletionPort.StreamCall streamCall,
            long startTimeMs,
            boolean pushToClient,
            int timeoutSeconds,
            ReplayTiming runtimeTiming,
            Long llmInvocationId,
            ReplayTiming.CurrentLlmDiagnostics diagnostics) {
        return handleToolCallStreamInternal(context, streamCall, startTimeMs, pushToClient, timeoutSeconds,
                runtimeTiming, llmInvocationId, diagnostics);
    }

    private CompletableFuture<LLM.ToolCallResponse> handleToolCallStreamInternal(
            AgentContext context,
            LlmCompletionPort.StreamCall streamCall,
            long startTimeMs,
            boolean pushToClient,
            int timeoutSeconds,
            ReplayTiming runtimeTiming,
            Long llmInvocationId,
            ReplayTiming.CurrentLlmDiagnostics diagnostics) {
        if (context != null && context.isRunCancelled()) {
            return failedFuture(new LlmCancelledException(context.getRunCancelReason(), null));
        }
        if (streamCall == null) {
            return failedFuture(new IllegalArgumentException("LLM stream call must not be null"));
        }

        CompletableFuture<LLM.ToolCallResponse> future = new CompletableFuture<>();
        StringBuilder allContent = new StringBuilder();
        StringBuilder allReasoning = new StringBuilder();
        StringBuilder streamBuffer = new StringBuilder();
        StringBuilder reasoningBuffer = new StringBuilder();
        // 与纯文本流同一套规则：模板标记不能进入 ledger 与直播帧。
        LlmControlTagSanitizer.StreamingFilter contentFilter = new LlmControlTagSanitizer.StreamingFilter();
        LlmControlTagSanitizer.StreamingFilter reasoningFilter = new LlmControlTagSanitizer.StreamingFilter();
        String messageId = canAllocateStreamMessageId(context) ? StringUtil.getUUID() : null;
        String reasoningMessageId = canAllocateStreamMessageId(context) ? StringUtil.getUUID() : null;
        int[] intervals = resolveIntervals();
        int[] tokenIndex = new int[]{1};
        // reasoning 与 content 是两条独立流；共用 content 计数器会让 reasoning 永远停在 1，
        // shouldFlush 恒真，等于每个 reasoning delta 都单独推送。
        int[] reasoningIndex = new int[]{1};
        Map<String, ToolCallAccumulator> toolCallAccumulators = new LinkedHashMap<>();
        Map<String, Long> lastToolDeltaAt = new LinkedHashMap<>();
        Map<String, String> lastToolDeltaFingerprint = new LinkedHashMap<>();
        Map<String, String> lastToolDeltaStableText = new LinkedHashMap<>();
        String[] finishReason = new String[1];
        String[] providerStateJson = new String[1];
        LlmUsageSnapshot[] usageHolder = new LlmUsageSnapshot[]{LlmUsageSnapshot.empty()};
        int[] chunkCount = new int[]{0};
        int[] toolDeltaCount = new int[]{0};
        // partial 只在取消时读取，按需生成快照，避免每个 chunk 都复制整个已累积正文。
        java.util.function.Supplier<String> partialContent = () -> snapshotToolPartial(allContent);

        try {
            streamCall.subscribe(event -> {
                try {
                    if (abortIfInactive(context, future, streamCall, partialContent)) {
                        return;
                    }
                    chunkCount[0]++;
                    if (diagnostics != null) {
                        diagnostics.noteChunk();
                    }
                    List<LlmToolCall> toolCalls = event == null ? null : event.getToolCalls();
                    if (toolCalls != null) {
                        toolDeltaCount[0] += toolCalls.size();
                        if (diagnostics != null && !toolCalls.isEmpty()) {
                            int argumentsLength = 0;
                            for (LlmToolCall toolCall : toolCalls) {
                                if (toolCall != null && toolCall.getArguments() != null) {
                                    argumentsLength += toolCall.getArguments().length();
                                }
                            }
                            diagnostics.noteToolCallDelta(argumentsLength);
                        }
                        mergeToolCalls(toolCalls, toolCallAccumulators);
                        if (!toolCalls.isEmpty() && runtimeTiming != null) {
                            runtimeTiming.markFirstToken();
                        }
                        if (!toolCalls.isEmpty()) {
                            emitToolCallDeltas(context, toolCallAccumulators, lastToolDeltaAt,
                                    lastToolDeltaFingerprint, lastToolDeltaStableText,
                                    pushToClient, llmInvocationId, false);
                        }
                    }

                    String chunkReasoning = ReasoningContentExtractor.extractDeltaReasoning(event);
                    String chunkContent = ReasoningContentExtractor.extractDeltaContent(event);
                    if ((StringUtils.isNotEmpty(chunkReasoning) || StringUtils.isNotEmpty(chunkContent))
                            && runtimeTiming != null) {
                        runtimeTiming.markFirstToken();
                    }
                    if (StringUtils.isNotEmpty(chunkContent)
                            && StringUtils.containsIgnoreCase(chunkContent, "<think")) {
                        ReasoningContentExtractor.SplitResult tagged =
                                ReasoningContentExtractor.split(chunkContent, chunkReasoning);
                        chunkContent = tagged.content();
                        if (StringUtils.isNotEmpty(tagged.reasoningContent())) {
                            chunkReasoning = tagged.reasoningContent();
                        }
                    }
                    chunkContent = contentFilter.append(chunkContent);
                    chunkReasoning = reasoningFilter.append(chunkReasoning);

                    if (StringUtils.isNotEmpty(chunkReasoning)) {
                        String reasoningDelta = appendReasoningChunk(allReasoning, chunkReasoning);
                        if (StringUtils.isNotEmpty(reasoningDelta)
                                && pushToClient && reasoningMessageId != null && context.getPrinter() != null) {
                            reasoningBuffer.append(reasoningDelta);
                            if (shouldFlush(reasoningIndex[0], intervals[0], intervals[1])
                                    || reasoningBuffer.length() >= 24) {
                                sendStreamEvent(context, reasoningMessageId, ReasoningContentExtractor.EVENT_TYPE,
                                        reasoningBuffer.toString(), runtimeTiming, false, llmInvocationId);
                                reasoningBuffer.setLength(0);
                            }
                            reasoningIndex[0]++;
                        }
                    }

                    if (StringUtils.isNotEmpty(chunkContent)) {
                        synchronized (allContent) {
                            allContent.append(chunkContent);
                        }
                        if (pushToClient && messageId != null && context.getPrinter() != null) {
                            streamBuffer.append(chunkContent);
                            if (shouldFlush(tokenIndex[0], intervals[0], intervals[1])) {
                                sendStreamEvent(context, messageId, context.getStreamMessageType(),
                                        streamBuffer.toString(), runtimeTiming, false, llmInvocationId);
                                streamBuffer.setLength(0);
                            }
                            tokenIndex[0]++;
                        }
                    }

                    if (event != null && StringUtils.isNotBlank(event.getFinishReason())) {
                        finishReason[0] = event.getFinishReason();
                        if (diagnostics != null) {
                            diagnostics.markStreamCompleted();
                        }
                    }
                    if (event != null && StringUtils.isNotBlank(event.getProviderStateJson())) {
                        providerStateJson[0] = event.getProviderStateJson();
                    }
                    usageHolder[0] = usageHolder[0].mergeLatest(
                            LlmUsageSnapshot.resolve(event == null ? null : event.getUsage()));
                } catch (Exception e) {
                    future.completeExceptionally(e);
                    streamCall.cancel();
                }
            }, error -> {
                if (context != null && context.isRunCancelled()) {
                    abortStream(context, future, streamCall, partialContent);
                    return;
                }
                completeExceptionallyIfActive(future, error);
            }, () -> {
                try {
                    if (abortIfInactive(context, future, streamCall, partialContent)) {
                        return;
                    }
                    emitToolCallDeltas(context, toolCallAccumulators, lastToolDeltaAt,
                            lastToolDeltaFingerprint, lastToolDeltaStableText,
                            pushToClient, llmInvocationId, true);
                    String contentTail = contentFilter.finish();
                    if (StringUtils.isNotEmpty(contentTail)) {
                        allContent.append(contentTail);
                        if (pushToClient && messageId != null && context.getPrinter() != null) {
                            streamBuffer.append(contentTail);
                        }
                    }
                    String reasoningTail = reasoningFilter.finish();
                    if (StringUtils.isNotEmpty(reasoningTail)) {
                        allReasoning.append(reasoningTail);
                        if (pushToClient && reasoningMessageId != null && context.getPrinter() != null) {
                            reasoningBuffer.append(reasoningTail);
                        }
                    }
                    ToolCallsBuild toolCallsBuild = buildToolCalls(toolCallAccumulators, context);
                    List<ToolCall> toolCalls = toolCallsBuild.toolCalls();
                    boolean truncatedToolCall = !toolCallsBuild.droppedToolNames().isEmpty();
                    ReasoningContentExtractor.SplitResult finalSplit =
                            ReasoningContentExtractor.split(allContent.toString(), allReasoning.toString());
                    String content = finalSplit.content();
                    String reasoningContent = finalSplit.reasoningContent();
                    boolean hasToolCalls = toolCalls != null && !toolCalls.isEmpty();
                    boolean hasReasoning = StringUtils.isNotBlank(reasoningContent);
                    boolean hasContent = StringUtils.isNotBlank(content);

                    if (pushToClient && reasoningMessageId != null && context.getPrinter() != null && hasReasoning) {
                        if (reasoningBuffer.length() > 0) {
                            sendStreamEvent(context, reasoningMessageId, ReasoningContentExtractor.EVENT_TYPE,
                                    reasoningBuffer.toString(), runtimeTiming, false, llmInvocationId);
                            reasoningBuffer.setLength(0);
                        }
                        completeRuntimeTiming(runtimeTiming);
                        sendStreamEvent(context, reasoningMessageId, ReasoningContentExtractor.EVENT_TYPE,
                                reasoningContent, runtimeTiming, true, llmInvocationId);
                    }
                    if (pushToClient && messageId != null && hasContent && context.getPrinter() != null) {
                        if (streamBuffer.length() > 0) {
                            sendStreamEvent(context, messageId, context.getStreamMessageType(),
                                    streamBuffer.toString(), runtimeTiming, false, llmInvocationId);
                            streamBuffer.setLength(0);
                        }
                        completeRuntimeTiming(runtimeTiming);
                        // moreRounds：本段之后是否还有模型轮（hasToolCalls=true 说明本轮调了工具，
                        // 循环会继续）。前端据此把中间轮发言封口成时间线上独立的助手文本行，
                        // 终轮则留在结论区由 result 收口 —— 对齐 ZCode 的行模型。
                        sendStreamEvent(context, messageId, context.getStreamMessageType(),
                                content, runtimeTiming, true, Map.of("moreRounds", hasToolCalls),
                                llmInvocationId);
                    }

                    completeRuntimeTiming(runtimeTiming);
                    if (!hasContent && !hasToolCalls && !hasReasoning && !truncatedToolCall) {
                        String requestId = context == null ? "-" : context.getRequestId();
                        log.warn("{} empty streaming tool-call response: chunks={}, toolDeltas={}, accumulators={}, finishReason={}, usage={}",
                                requestId, chunkCount[0], toolDeltaCount[0], toolCallAccumulators.size(),
                                finishReason[0], usageHolder[0].getTotalTokens());
                        future.completeExceptionally(new IllegalArgumentException(
                                String.format("Empty response from streaming LLM (chunks=%d, toolDeltas=%d, accumulators=%d, finishReason=%s). "
                                                + "Check model endpoint, tools schema size, and whether tool_call deltas were dropped.",
                                        chunkCount[0], toolDeltaCount[0], toolCallAccumulators.size(), finishReason[0])));
                        return;
                    }

                    LLM.ToolCallResponse response = LLM.ToolCallResponse.builder()
                            .content(hasContent ? content : null)
                            .reasoningContent(hasReasoning ? reasoningContent : null)
                            .toolCalls(toolCalls)
                            .truncated(truncatedToolCall)
                            .droppedToolNames(toolCallsBuild.droppedToolNames())
                            .droppedToolCallId(toolCallsBuild.droppedToolCallId())
                            .droppedArgsLength(toolCallsBuild.droppedArgsLength())
                            .providerStateJson(providerStateJson[0])
                            .streamMessageId(messageId)
                            .finishReason(finishReason[0])
                            .duration(System.currentTimeMillis() - startTimeMs)
                            .timing(snapshotTiming(runtimeTiming))
                            .build();
                    applyUsage(response, usageHolder[0]);
                    future.complete(response);
                } catch (Exception e) {
                    future.completeExceptionally(e);
                }
            });
        } catch (Exception e) {
            future.completeExceptionally(e);
        }
        armStream(context, future, streamCall, partialContent, timeoutSeconds);
        return future;
    }

    private void armStream(AgentContext context,
                           CompletableFuture<?> future,
                           LlmCompletionPort.StreamCall streamCall,
                           java.util.function.Supplier<String> partialContent,
                           int timeoutSeconds) {
        Runnable unregister = context == null
                ? () -> {
                }
                : context.registerRunAbort(() -> abortStream(context, future, streamCall, partialContent));
        wireStreamLifecycle(future, streamCall, timeoutSeconds, unregister);
    }

    private static void wireStreamLifecycle(CompletableFuture<?> future,
                                            LlmCompletionPort.StreamCall streamCall,
                                            int timeoutSeconds,
                                            Runnable unregister) {
        if (future == null) {
            return;
        }
        Runnable release = () -> {
            if (unregister != null) {
                unregister.run();
            }
            cancelQuietly(streamCall);
        };
        if (timeoutSeconds > 0) {
            CompletableFuture.delayedExecutor(timeoutSeconds, TimeUnit.SECONDS).execute(() -> {
                if (future.completeExceptionally(new TimeoutException("LLM stream timeout after " + timeoutSeconds + "s"))) {
                    release.run();
                }
            });
        }
        future.whenComplete((ignored, error) -> release.run());
    }

    private static boolean abortIfInactive(AgentContext context,
                                           CompletableFuture<?> future,
                                           LlmCompletionPort.StreamCall streamCall,
                                           java.util.function.Supplier<String> partialContent) {
        if (future.isDone()) {
            cancelQuietly(streamCall);
            return true;
        }
        if (context != null && context.isRunCancelled()) {
            abortStream(context, future, streamCall, partialContent);
            return true;
        }
        return false;
    }

    private static void abortStream(AgentContext context,
                                    CompletableFuture<?> future,
                                    LlmCompletionPort.StreamCall streamCall,
                                    java.util.function.Supplier<String> partialContent) {
        if (future == null || future.isDone()) {
            cancelQuietly(streamCall);
            return;
        }
        String partial = null;
        if (partialContent != null) {
            try {
                partial = partialContent.get();
            } catch (RuntimeException ignored) {
                partial = null;
            }
        }
        String reason = context == null ? null : context.getRunCancelReason();
        future.completeExceptionally(new LlmCancelledException(reason, partial));
        cancelQuietly(streamCall);
    }

    private static void completeExceptionallyIfActive(CompletableFuture<?> future, Throwable error) {
        if (future != null && !future.isDone()) {
            future.completeExceptionally(error);
        }
    }

    private static void cancelQuietly(LlmCompletionPort.StreamCall streamCall) {
        if (streamCall != null) {
            try {
                streamCall.cancel();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private boolean canAllocateStreamMessageId(AgentContext context) {
        return context != null
                && Boolean.TRUE.equals(context.getIsStream())
                && StringUtils.isNotBlank(context.getStreamMessageType());
    }

    private void sendStreamEvent(AgentContext context,
                                 String messageId,
                                 String messageType,
                                 Object message,
                                 ReplayTiming runtimeTiming,
                                 boolean isFinal,
                                 Long llmInvocationId) {
        sendStreamEvent(context, messageId, messageType, message, runtimeTiming, isFinal, null, llmInvocationId);
    }

    /** 带额外 resultMap 键的流事件：帧语义由前端按 these keys 解释（如 moreRounds 分段标记）。 */
    private void sendStreamEvent(AgentContext context,
                                 String messageId,
                                 String messageType,
                                 Object message,
                                 ReplayTiming runtimeTiming,
                                 boolean isFinal,
                                 Map<String, Object> extraResultMap,
                                 Long llmInvocationId) {
        if (context == null || context.getPrinter() == null) {
            return;
        }
        if (runtimeTiming == null
                && (extraResultMap == null || extraResultMap.isEmpty())
                && llmInvocationId == null) {
            context.getPrinter().send(messageId, messageType, message, isFinal);
            return;
        }
        Map<String, Object> resultMap = new LinkedHashMap<>();
        if (llmInvocationId != null) {
            // 时间线目录和实时 SSE 共用 llm:<invocationId> 作为稳定 itemId。
            resultMap.put("llmInvocationId", llmInvocationId);
        }
        if (runtimeTiming != null) {
            resultMap.put("timing", snapshotTiming(runtimeTiming));
        }
        if (extraResultMap != null) {
            resultMap.putAll(extraResultMap);
        }
        context.getPrinter().sendWithResultMap(messageId, messageType, message, resultMap, isFinal);
    }

    private void completeRuntimeTiming(ReplayTiming timing) {
        ReplayTiming.finishRuntime(timing);
    }

    private ReplayTiming snapshotTiming(ReplayTiming timing) {
        return ReplayTiming.copyOf(timing);
    }

    private int[] resolveIntervals() {
        String rawConfig = cuteConfig == null || cuteConfig.getMessageInterval() == null
                ? "1,3"
                : cuteConfig.getMessageInterval().getOrDefault("llm", "1,3");
        String[] intervalConfig = rawConfig.split(",");
        if (intervalConfig.length < 2) {
            log.warn("消息间隔配置格式非法，回退默认值 1,3: {}", rawConfig);
            return new int[]{1, 3};
        }
        try {
            int firstInterval = Math.max(1, Integer.parseInt(intervalConfig[0].trim()));
            int sendInterval = Math.max(1, Integer.parseInt(intervalConfig[1].trim()));
            return new int[]{firstInterval, sendInterval};
        } catch (NumberFormatException e) {
            log.warn("消息间隔配置无法解析，回退默认值 1,3: {}", rawConfig);
            return new int[]{1, 3};
        }
    }

    private boolean shouldFlush(int tokenIndex, int firstInterval, int sendInterval) {
        return tokenIndex == firstInterval || tokenIndex % sendInterval == 0;
    }

    /**
     * 追加 reasoning 增量。用 CharSequence 前缀比较代替 {@code all.toString()}，
     * 避免每个 chunk 都复制已累积的完整推理正文。
     */
    static String appendReasoningChunk(StringBuilder all, String chunk) {
        if (chunk == null || chunk.isEmpty()) {
            return "";
        }
        if (all.length() == 0) {
            all.append(chunk);
            return chunk;
        }
        if (startsWith(chunk, all)) {
            // 累计快照：只把新增后缀当 delta。
            String delta = chunk.substring(all.length());
            all.setLength(0);
            all.append(chunk);
            return delta;
        }
        // 其余一律按增量追加。此前「chunk 是已累积文本前缀」会被当成重复快照丢弃，
        // 但合法的增量片段同样可能是前缀，丢弃会静默丢失推理内容。
        all.append(chunk);
        return chunk;
    }

    private static boolean startsWith(CharSequence text, CharSequence prefix) {
        if (text == null || prefix == null || text.length() < prefix.length()) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if (text.charAt(i) != prefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 追加当前 chunk 并计算可见长度。marker 只会出现一次且一旦出现就不再展开，
     * 因此只需从上次扫描位置附近继续查找，避免每个 chunk 全量重扫。
     *
     * @return 是否有新的可见内容被写进 streamBuffer
     */
    private static boolean appendVisibleContent(StringBuilder allContent,
                                                String chunkContent,
                                                String hiddenStartMarker,
                                                int[] hiddenMarkerIndex,
                                                StringBuilder streamBuffer,
                                                int[] emittedLength,
                                                boolean pushContent) {
        synchronized (allContent) {
            int previousLength = allContent.length();
            allContent.append(chunkContent);
            int markerIndex = hiddenMarkerIndex[0];
            if (markerIndex < 0 && StringUtils.isNotBlank(hiddenStartMarker)) {
                int searchFrom = Math.max(0, previousLength - hiddenStartMarker.length() + 1);
                markerIndex = allContent.indexOf(hiddenStartMarker, searchFrom);
                hiddenMarkerIndex[0] = markerIndex;
            }
            int visibleLength = markerIndex >= 0 ? markerIndex : allContent.length();
            if (!pushContent || visibleLength <= emittedLength[0]) {
                return false;
            }
            streamBuffer.append(allContent, emittedLength[0], visibleLength);
            emittedLength[0] = visibleLength;
            return true;
        }
    }

    /** 取消时生成可见正文快照；与订阅线程的追加共用同一把锁。 */
    private static String snapshotPartial(StringBuilder allContent, String hiddenStartMarker) {
        synchronized (allContent) {
            String visible = extractVisibleContent(allContent, hiddenStartMarker);
            String trimmed = visible.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
    }

    private static String snapshotToolPartial(StringBuilder allContent) {
        synchronized (allContent) {
            return allContent.toString().trim();
        }
    }

    private static String extractVisibleContent(CharSequence allContent, String hiddenStartMarker) {
        String content = allContent.toString();
        if (StringUtils.isBlank(hiddenStartMarker)) {
            return content;
        }
        int markerIndex = content.indexOf(hiddenStartMarker);
        return markerIndex >= 0 ? content.substring(0, markerIndex) : content;
    }

    static void mergeToolCalls(List<LlmToolCall> toolCalls,
                               Map<String, ToolCallAccumulator> toolCallAccumulators) {
        if (toolCalls == null || toolCalls.isEmpty()) {
            return;
        }
        List<ToolCallAccumulator> current = new ArrayList<>(toolCallAccumulators.values());
        Set<ToolCallAccumulator> usedInChunk = Collections.newSetFromMap(new IdentityHashMap<>());
        for (LlmToolCall toolCall : toolCalls) {
            if (toolCall == null) {
                continue;
            }
            ToolCallAccumulator accumulator = findAccumulator(
                    current, toolCall, toolCalls.size(), usedInChunk);
            if (accumulator == null) {
                accumulator = new ToolCallAccumulator();
                toolCallAccumulators.put(accumulator.streamKey, accumulator);
                current.add(accumulator);
            }
            accumulator.merge(toolCall);
            usedInChunk.add(accumulator);
        }
    }

    private static ToolCallAccumulator findAccumulator(List<ToolCallAccumulator> current,
                                                       LlmToolCall toolCall,
                                                       int chunkSize,
                                                       Set<ToolCallAccumulator> usedInChunk) {
        if (StringUtils.isNotBlank(toolCall.getItemId())) {
            for (ToolCallAccumulator accumulator : current) {
                if (!usedInChunk.contains(accumulator)
                        && StringUtils.equals(toolCall.getItemId(), accumulator.itemId)) {
                    return accumulator;
                }
            }
            ToolCallAccumulator rebind = findSingleRebindCandidate(
                    current, usedInChunk, toolCall.getName(), accumulator -> StringUtils.isBlank(accumulator.itemId));
            if (rebind != null) {
                return rebind;
            }
            return null;
        }
        if (toolCall.getIndex() != null) {
            for (ToolCallAccumulator accumulator : current) {
                if (!usedInChunk.contains(accumulator)
                        && toolCall.getIndex().equals(accumulator.index)) {
                    return accumulator;
                }
            }
            ToolCallAccumulator rebind = findSingleRebindCandidate(
                    current, usedInChunk, toolCall.getName(), accumulator -> accumulator.index == null);
            if (rebind != null) {
                return rebind;
            }
            return null;
        }
        if (StringUtils.isNotBlank(toolCall.getId())) {
            for (ToolCallAccumulator accumulator : current) {
                if (!usedInChunk.contains(accumulator)
                        && StringUtils.equals(toolCall.getId(), accumulator.id)) {
                    return accumulator;
                }
            }
            ToolCallAccumulator rebind = findSingleRebindCandidate(
                    current, usedInChunk, toolCall.getName(), accumulator -> StringUtils.isBlank(accumulator.id));
            if (rebind != null) {
                return rebind;
            }
            return null;
        }
        if (StringUtils.isNotBlank(toolCall.getName())) {
            List<ToolCallAccumulator> sameName = current.stream()
                    .filter(accumulator -> !usedInChunk.contains(accumulator))
                    .filter(accumulator -> StringUtils.equals(toolCall.getName(), accumulator.name))
                    .toList();
            if (sameName.size() == 1) {
                return sameName.get(0);
            }
            if (sameName.size() > 1 && chunkSize > 1) {
                // 候选表已排除本 chunk 里用掉的累加器，所以匿名 delta 只能按出现顺序
                // 落到「剩余候选里的第一个」；用 chunk 原始下标会跳过或错位。
                return sameName.get(0);
            }
            if (sameName.size() > 1 && chunkSize == 1) {
                throw new IllegalStateException("Ambiguous same-name tool-call delta without stable identity");
            }
        }
        List<ToolCallAccumulator> unused = current.stream()
                .filter(accumulator -> !usedInChunk.contains(accumulator))
                .toList();
        if (unused.size() == 1) {
            return unused.get(0);
        }
        // chunk 内有两个以上无身份 delta 时，供应商顺序是唯一可用的归属线索：
        // 依次取剩余候选的第一个，前序 delta 已消费的不会再被选中。
        if (chunkSize > 1 && !unused.isEmpty()) {
            return unused.get(0);
        }
        if (unused.size() > 1 && chunkSize == 1) {
            throw new IllegalStateException("Ambiguous tool-call delta without stable identity");
        }
        return null;
    }

    private static ToolCallAccumulator findSingleRebindCandidate(
            List<ToolCallAccumulator> current,
            Set<ToolCallAccumulator> usedInChunk,
            String name,
            java.util.function.Predicate<ToolCallAccumulator> unbound) {
        List<ToolCallAccumulator> candidates = current.stream()
                .filter(accumulator -> !usedInChunk.contains(accumulator))
                .filter(unbound)
                .filter(accumulator -> StringUtils.isBlank(name)
                        || StringUtils.isBlank(accumulator.name)
                        || StringUtils.equals(name, accumulator.name))
                .toList();
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    ToolCallsBuild buildToolCalls(Map<String, ToolCallAccumulator> accumulators,
                                  AgentContext context) {
        List<ToolCall> toolCalls = new ArrayList<>();
        List<String> droppedToolNames = new ArrayList<>();
        String droppedToolCallId = null;
        int droppedArgsLength = 0;
        String requestId = context == null ? "-" : context.getRequestId();
        for (ToolCallAccumulator accumulator : accumulators.values()) {
            ToolCall toolCall = accumulator.toToolCall(requestId);
            if (toolCall != null) {
                toolCalls.add(toolCall);
                continue;
            }
            // toToolCall 返回 null 有两种原因：没有工具名（不是有效调用），
            // 或参数不是完整 JSON（通常就是输出被截断）。只有后者才需要上报。
            if (StringUtils.isNotBlank(accumulator.name)) {
                droppedToolNames.add(accumulator.name);
                if (droppedToolCallId == null) {
                    droppedToolCallId = accumulator.id;
                }
                droppedArgsLength = Math.max(droppedArgsLength, accumulator.arguments.length());
            }
        }
        return new ToolCallsBuild(toolCalls, droppedToolNames, droppedToolCallId, droppedArgsLength);
    }

    /**
     * 工具调用构建结果。droppedToolNames 非空代表有调用因参数不完整被丢弃，
     * 调用方必须把它当成截断，而不是「模型没有调用工具」。
     */
    record ToolCallsBuild(List<ToolCall> toolCalls,
                          List<String> droppedToolNames,
                          String droppedToolCallId,
                          int droppedArgsLength) {
    }

    /**
     * 发送累计工具参数预览。预览是瞬时 UI 数据，不进入工作记忆或执行账本。
     */
    private void emitToolCallDeltas(AgentContext context,
                                    Map<String, ToolCallAccumulator> accumulators,
                                    Map<String, Long> lastEmittedAt,
                                    Map<String, String> lastFingerprint,
                                    Map<String, String> lastStableText,
                                    boolean pushToClient,
                                    Long llmInvocationId,
                                    boolean force) {
        if (!pushToClient || context == null || context.getPrinter() == null || accumulators == null) {
            return;
        }
        long now = System.nanoTime();
        long minIntervalNanos = 50_000_000L;
        for (Map.Entry<String, ToolCallAccumulator> entry : accumulators.entrySet()) {
            ToolCallAccumulator accumulator = entry.getValue();
            if (accumulator == null || StringUtils.isBlank(accumulator.name)) {
                continue;
            }
            String raw = StringUtils.defaultString(accumulator.arguments);
            ToolArgumentPreviewSanitizer.Preview preview =
                    ToolArgumentPreviewSanitizer.preview(accumulator.name, raw);
            String sanitized = preview.text();
            // 指纹必须带未截断总长与行数：2000 行相同内容时尾部窗口文本不变，
            // 只看窗口会把后续帧全去重掉，计数再次冻结。
            String fingerprint = accumulator.streamKey + "|" + accumulator.id + "|"
                    + accumulator.name + "|" + preview.argumentsLength()
                    + "|" + preview.bodyLineCount() + "|" + sanitized;
            if (fingerprint.equals(lastFingerprint.get(entry.getKey()))) {
                continue;
            }
            Long previous = lastEmittedAt.get(entry.getKey());
            if (!force && previous != null && now - previous < minIntervalNanos) {
                continue;
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("messageType", "tool_call_delta");
            payload.put("status", "streaming");
            payload.put("streamToolKey", accumulator.streamKey);
            if (StringUtils.isNotBlank(accumulator.itemId)) {
                payload.put("toolItemId", accumulator.itemId);
            }
            if (StringUtils.isNotBlank(accumulator.id)) {
                payload.put("toolCallId", accumulator.id);
            }
            payload.put("toolName", accumulator.name);
            payload.put("argumentsText", sanitized);
            payload.put("argumentsRaw", sanitized);
            payload.put("argsStreaming", true);
            payload.put("truncated", preview.truncated());
            // 未截断计数：窗口文本有界，计数靠这三个数持续增长；
            // 增量通道下同一组数可做 append 校验，不依赖窗口形状。
            payload.put("argumentsLength", preview.argumentsLength());
            payload.put("argumentsBodyLength", preview.bodyLength());
            payload.put("argumentsLineCount", preview.bodyLineCount());
            // 增量通道：只发稳定前缀的新增片段，投影层校验连续性后
            // 转 appendText(inputText)；前缀被改写（如完整 JSON 重新
            // 序列化）时标 reset，投影层整行 upsert 窗口回退，不拼错。
            String stableText = StringUtils.defaultString(preview.stableText());
            String previousStable = lastStableText.getOrDefault(entry.getKey(), "");
            boolean deltaReset = !stableText.startsWith(previousStable);
            payload.put("argumentsDeltaReset", deltaReset);
            payload.put("argumentsDeltaFrom", previousStable.length());
            payload.put("argumentsStableLength", stableText.length());
            if (!deltaReset) {
                payload.put("argumentsDelta",
                        stableText.substring(previousStable.length()));
            }
            if (llmInvocationId != null) {
                payload.put("llmInvocationId", llmInvocationId);
            }
            context.getPrinter().send(accumulator.streamKey, "tool_call_delta", payload, false);
            lastEmittedAt.put(entry.getKey(), now);
            lastFingerprint.put(entry.getKey(), fingerprint);
            lastStableText.put(entry.getKey(),
                    StringUtils.defaultString(preview.stableText()));
        }
    }

    private void applyUsage(LLM.ToolCallResponse response, LlmUsageSnapshot usage) {
        LlmUsageSnapshot.applyTo(response, usage);
    }

    static class ToolCallAccumulator {
        private final String streamKey = "stream:" + StringUtil.getUUID();
        private Integer index;
        private String id;
        private String itemId;
        private String type;
        private String name;
        private String arguments = "";

        void merge(LlmToolCall toolCall) {
            if (toolCall.getIndex() != null) {
                index = toolCall.getIndex();
            }
            if (StringUtils.isNotBlank(toolCall.getId())) {
                id = toolCall.getId();
            }
            if (StringUtils.isNotBlank(toolCall.getItemId())) {
                itemId = toolCall.getItemId();
            }
            if (StringUtils.isNotBlank(toolCall.getType())) {
                type = toolCall.getType();
            }
            if (StringUtils.isNotBlank(toolCall.getName())) {
                name = toolCall.getName();
            }
            String incoming = StringUtils.defaultString(toolCall.getArguments());
            if (StringUtils.isBlank(incoming)) {
                return;
            }
            if (StringUtils.isBlank(arguments)) {
                arguments = incoming;
            } else if (incoming.startsWith(arguments)) {
                // 累计快照：直接替换。
                arguments = incoming;
            } else {
                // 其余按增量追加。合法 delta 可能是已累积文本的前缀，不能当成重复快照丢弃。
                arguments = arguments + incoming;
            }
        }

        ToolCall toToolCall() {
            return toToolCall("-");
        }

        ToolCall toToolCall(String requestId) {
            if (StringUtils.isBlank(name)) {
                return null;
            }
            String normalizedArguments = StringUtils.isBlank(arguments) ? "{}" : arguments.trim();
            if (!isCompleteObject(normalizedArguments)) {
                // 丢弃的通常是「参数写到一半被截断」的调用，尾部恰好最可能带着 token/key。
                // 先取尾部窗口再脱敏：先脱敏后截尾会把整段压成 ...[truncated]，看不到真正尾部。
                String tail = StringUtils.right(normalizedArguments,
                        ToolArgumentPreviewSanitizer.DEFAULT_MAX_LENGTH);
                String sanitized = ToolArgumentPreviewSanitizer.sanitize(tail);
                log.warn("{} drop incomplete tool call: name={}, argsLength={}, tail={}",
                        requestId, name, normalizedArguments.length(),
                        StringUtils.right(sanitized, 120));
                return null;
            }
            return ToolCall.builder()
                    // Responses 协议里函数调用可能只给 item_id、不给 call_id；
                    // 用 itemId 兜底比凭空生成 UUID 更能保持工具结果连续性。
                    .id(StringUtils.defaultIfBlank(
                            id, StringUtils.defaultIfBlank(itemId, StringUtil.getUUID())))
                    .itemId(itemId)
                    .type(StringUtils.defaultIfBlank(type, "function"))
                    .streamKey(streamKey)
                    .function(ToolCall.Function.builder()
                            .name(name)
                            .arguments(normalizedArguments)
                            .build())
                    .build();
        }

        private static boolean isCompleteObject(String value) {
            try {
                return JSON.parse(value) instanceof JSONObject;
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    private <T> CompletableFuture<T> failedFuture(Throwable error) {
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(error);
        return future;
    }

    @Data
    @AllArgsConstructor
    public static class StringStreamResult {
        private String content;
        private LlmUsageSnapshot usage;
        private String providerStateJson;
    }
}
