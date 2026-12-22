package org.wwz.ai.domain.agent.runtime.tool.common;


import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamListener;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamRequest;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamSession;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.FileArtifactUploader;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactFileInfo;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.dto.DeepSearchRequest;
import org.wwz.ai.domain.agent.runtime.dto.DeepSearchResponse;
import org.wwz.ai.domain.agent.runtime.dto.FileRequest;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolTimeoutPolicy;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileRegistration;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePaths;
import org.wwz.ai.domain.agent.runtime.util.StringUtil;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationSnapshotRecord;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchChapter;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchStage;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.DeepSearchToolOutput;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * DeepSearch 外部流式工具。
 * <p>
 * 负责把远端阶段事件转成 Agent 可消费的结构化结果，并把远端会话句柄绑定到当前请求，
 * 这样用户取消或超时时可以主动中断上游连接。
 */
@Slf4j
public class DeepSearchTool implements BaseTool {

    private static final String DESCRIPTION =
            "这是一个深度搜索和网页研究工具，可以围绕一个主题搜索互联网并生成研究报告。"
                    + "query 可以直接包含用户提供的 http(s) URL；工具会精确抓取这些页面，"
                    + "并继续结合关键词搜索和页面内链接完成研究。";

    /**
     * deep_search 保底超时时间，避免外部流式接口异常时导致 future.get() 长时间阻塞。
     */
    private static final long DEEP_SEARCH_TIMEOUT_MINUTES = 20L;
    /**
     * deep_search HTTP 连接超时时间。
     */
    private static final long DEEP_SEARCH_CONNECT_TIMEOUT_SECONDS = 30L;
    /**
     * deep_search HTTP 读写超时时间。
     */
    private static final long DEEP_SEARCH_IO_TIMEOUT_MINUTES = 20L;
    /**
     * 报告正文的前端推送间隔。Python 已经按 token 批量产出，这里只做轻量时间节流，
     * 保证首帧尽快出现，并避免把整份累计正文每秒重复推送几十次。
     */
    private static final long REPORT_PUSH_INTERVAL_MS = 250L;

    public static final String TOOL_NAME = "deep_search";

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NETWORK, true, true).toBuilder()
                .timeout(ToolTimeoutPolicy.timed(1_200_000L, 1_200_000L, false))
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.BEST_EFFORT, "深度搜索已取消"))
                .build();
    }

    @Override
    public String getDescription() {
        return DESCRIPTION;
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> taskParam = new HashMap<>();
        taskParam.put("type", "string");
        taskParam.put(
                "description",
                "需要研究的完整主题、要求及描述；用户提供网页 URL 时直接写在此 query 中");
        Map<String, Object> reportFileNameParam = new HashMap<>();
        reportFileNameParam.put("type", "string");
        reportFileNameParam.put("maxLength", DeepSearchFileNamePolicy.MAX_REPORT_FILE_NAME_LENGTH);
        reportFileNameParam.put(
                "description",
                "最终研究报告文件名称，必填；可省略 .md，系统会自动补全；补全后总长度不超过20个字符（含 .md），例如：新能源汽车行业报告.md");
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("type", "object");
        Map<String, Object> properties = new HashMap<>();
        properties.put("query", taskParam);
        properties.put("reportFileName", reportFileNameParam);
        parameters.put("properties", properties);
        parameters.put("required", List.of("query", "reportFileName"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext ctx) {
        if (ctx == null) {
            return buildFailurePayload("deep_search执行失败：缺少 AgentContext");
        }
        final AtomicReference<RemoteStreamSession> streamSession = new AtomicReference<>();

        try {
            Map<String, Object> params = (Map<String, Object>) input;
            String query = (String) params.get("query");
            String requestedReportFileName = params.get("reportFileName") == null
                    ? null
                    : String.valueOf(params.get("reportFileName"));
            String reportFileNameError = DeepSearchFileNamePolicy.validateReportFileName(requestedReportFileName);
            if (reportFileNameError != null) {
                return buildFailurePayload("deep_search执行失败：" + reportFileNameError);
            }
            String reportFileName = DeepSearchFileNamePolicy.resolveReportFileName(requestedReportFileName);
            CuteConfig cuteConfig = ctx.requireRuntimeDependencies().requireCuteConfig();
            Map<String, Object> srcConfig = new HashMap<>();

            Map<String, Object> bingConfig = new HashMap<>();
            bingConfig.put("count", Integer.parseInt(cuteConfig.getDeepSearchPageCount()));
            srcConfig.put("bing", bingConfig);
            DeepSearchRequest request = DeepSearchRequest.builder()
                    .request_id(ctx.getRequestId() + ":" + StringUtil.generateRandomString(5))
                    .query(query)
                    .report_file_name(reportFileName)
                    .agent_id("1")
                    .scene_type("auto_agent")
                    .src_configs(srcConfig)
                    .stream(true)
                    .content_stream(ctx.getIsStream())
                    .build();
            ToolArtifactSource artifactSource = ctx.requireCurrentToolArtifactSource(getName());

            Future<ToolResultPayload> future = callDeepSearchStream(ctx, request, artifactSource, streamSession);
            return future.get(DEEP_SEARCH_TIMEOUT_MINUTES, TimeUnit.MINUTES);
        } catch (TimeoutException e) {
            RemoteStreamSession session = streamSession.get();
            if (session != null) {
                session.cancel();
            }
            log.error("{} deep_search timeout after {} minutes", ctx.getRequestId(), DEEP_SEARCH_TIMEOUT_MINUTES, e);
            return buildFailurePayload("deep_search执行超时，已终止本次搜索，请基于当前已获取的信息继续处理。");
        } catch (Exception e) {
            log.error("{} deep_search agent error", ctx.getRequestId(), e);
            return buildFailurePayload("deep_search执行失败：" + StringUtils.defaultIfBlank(e.getMessage(), "未知异常"));
        }
    }

    /**
     * 调用 DeepSearch；流会话仅存于本次调用的 streamSession，不写入实例字段。
     */
    private CompletableFuture<ToolResultPayload> callDeepSearchStream(AgentContext ctx,
                                                                       DeepSearchRequest searchRequest,
                                                                       ToolArtifactSource artifactSource,
                                                                       AtomicReference<RemoteStreamSession> streamSession) {
        CompletableFuture<ToolResultPayload> future = new CompletableFuture<>();
        if (searchRequest == null) {
            future.complete(buildFailurePayload("deep_search执行失败：请求不能为空"));
            return future;
        }
        try {
            CuteConfig cuteConfig = ctx.requireRuntimeDependencies().requireCuteConfig();
            String url = cuteConfig.getDeepSearchUrl() + "/v1/tool/deepsearch";
            log.info("{} deep_search request queryLength={} reportFileName={}",
                    ctx.getRequestId(),
                    StringUtils.length(searchRequest.getQuery()),
                    searchRequest.getReport_file_name());

            AtomicInteger eventIndex = new AtomicInteger(0);
            AtomicLong lastReportPushAt = new AtomicLong(0);
            AtomicReference<String> resultRef = new AtomicReference<>("搜索结果为空");
            String toolCallId = artifactSource == null ? null : artifactSource.getToolCallId();
            // live 与历史 projector 使用同一消息身份，避免每个阶段另起一张卡。
            AtomicReference<String> messageIdRef = new AtomicReference<>(
                    StringUtils.isNotBlank(toolCallId)
                            ? toolCallId + ":deep_search"
                            : StringUtil.getUUID()
            );
            Map<String, Object> liveIdentity = new HashMap<>();
            liveIdentity.put("toolName", getName());
            if (StringUtils.isNotBlank(toolCallId)) {
                liveIdentity.put("toolCallId", toolCallId);
            }
            Map<String, Object> liveInput = new HashMap<>();
            liveInput.put("query", searchRequest.getQuery());
            liveInput.put("reportFileName", DeepSearchFileNamePolicy.resolveReportFileName(
                    searchRequest.getReport_file_name()));
            liveIdentity.put("toolParam", liveInput);
            // 同一次流调用的 search 事件复用同一 basename，且中间文件沿用最终报告名。
            String finalReportFileName = DeepSearchFileNamePolicy.resolveReportFileName(
                    searchRequest.getReport_file_name());
            String searchResultFileName = DeepSearchFileNamePolicy.buildSearchResultFileName(finalReportFileName);
            StringBuilder stringBuilderAll = new StringBuilder();
            AtomicBoolean finalAnswerUploaded = new AtomicBoolean(false);
            DeepSearchStructuredResultBuilder resultBuilder = new DeepSearchStructuredResultBuilder(searchRequest.getQuery());
            resultBuilder.setReportFileName(finalReportFileName);
             FileArtifactUploader fileArtifactUploader = new FileArtifactUploader(ctx);
            String digitalEmployee = ctx.getToolCollection().getDigitalEmployee(getName());
            RemoteStreamSession session = ctx.requireRuntimeDependencies().requireRemoteStreamPort().openStream(RemoteStreamRequest.builder()
                    .method("POST")
                    .url(url)
                    .headers(Map.of(
                            "Accept", "text/event-stream",
                            "Cache-Control", "no-cache",
                            "Content-Type", "application/json"
                    ))
                    .body(JSONObject.toJSONString(searchRequest))
                    .connectTimeoutSeconds(DEEP_SEARCH_CONNECT_TIMEOUT_SECONDS)
                    .readTimeoutSeconds(TimeUnit.MINUTES.toSeconds(DEEP_SEARCH_IO_TIMEOUT_MINUTES))
                    .writeTimeoutSeconds(TimeUnit.MINUTES.toSeconds(DEEP_SEARCH_IO_TIMEOUT_MINUTES))
                    .callTimeoutSeconds(TimeUnit.MINUTES.toSeconds(DEEP_SEARCH_IO_TIMEOUT_MINUTES))
                    .build(), new RemoteStreamListener() {
                @Override
                public void onOpen() {
                    log.info("{} deep_search stream opened", ctx.getRequestId());
                }

                @Override
                public void onLine(String line) {
                    try {
                        if (!line.startsWith("data:")) {
                            return;
                        }
                        String data = line.substring(5).trim();
                        if ("[DONE]".equals(data)) {
                            return;
                        }
                        if (data.startsWith("heartbeat")) {
                            return;
                        }
                        int eventNumber = eventIndex.incrementAndGet();
                        DeepSearchResponse searchResponse = JSONObject.parseObject(data, DeepSearchResponse.class);
                        searchResponse.setToolCallId(toolCallId);
                        if (eventNumber == 1 || eventNumber % 100 == 0) {
                            log.info("{} deep_search recv event={} type={} final={} answerLength={}",
                                    ctx.getRequestId(), eventNumber, searchResponse.getMessageType(),
                                    searchResponse.getIsFinal(), StringUtils.length(searchResponse.getAnswer()));
                        }
                        // 使用标准 SSE 客户端逐条消费事件，避免 extend 被上游缓冲后延迟透传。
                        if (searchResponse.getIsFinal()) {
                            if (StringUtils.isBlank(searchResponse.getAnswer())) {
                                searchResponse.setAnswer(stringBuilderAll.toString());
                            }
                            if (searchResponse.getAnswer().isEmpty()) {
                                log.error("{} deep search answer empty", ctx.getRequestId());
                                resultRef.set("搜索结果为空");
                                return;
                            }
                            resultBuilder.recordFinalAnswer(searchResponse.getQuery(), searchResponse.getAnswer());
                             saveFinalReportWithRetry(ctx, artifactSource, finalReportFileName,
                                     searchResponse.getAnswer(), finalAnswerUploaded);
                            resultBuilder.setReportSaved(finalAnswerUploaded.get());
                            // 总结文章全量回传，供 observation / fallback 使用，不再截断
                            resultRef.set(searchResponse.getAnswer());

                            DeepSearchStage finalReportStage = resultBuilder.reportStage(
                                    searchResponse.getAnswer(),
                                    true
                            );
                            DeepSearchResponse reportEvent = canonicalEvent(
                                    resultBuilder.getQuery(),
                                    resultBuilder.getChapters(),
                                    finalReportStage,
                                    searchResponse
                            );
                            reportEvent.setFileInfo(
                                    ToolArtifactFileInfo.fromToolCall(ctx, toolCallId)
                            );
                            snapshotDeepSearchOutput(
                                    ctx,
                                    toolCallId,
                                    resultBuilder,
                                    searchResponse.getAnswer(),
                                    true
                            );
                            ctx.getPrinter().send(
                                    messageIdRef.get(),
                                    "deep_search",
                                    reportEvent,
                                    liveIdentity,
                                    digitalEmployee,
                                    true
                            );
                            return;
                        }

                        DeepSearchStage stage = resultBuilder.recordEvent(searchResponse);
                        DeepSearchResponse eventResponse = canonicalEvent(
                                resultBuilder.getQuery(),
                                resultBuilder.getChapters(),
                                stage,
                                searchResponse
                        );

                        Map<String, Object> contentMap = new HashMap<>();
                        if (eventResponse.getSearchResult() != null
                                && eventResponse.getSearchResult().getQuery() != null
                                && eventResponse.getSearchResult().getDocs() != null) {
                            List<String> eventQueries = eventResponse.getSearchResult().getQuery();
                            List<List<DeepSearchResponse.SearchDoc>> eventDocs = eventResponse.getSearchResult().getDocs();
                            // query/docs 可能因章节补搜不同步，按较短一侧对齐，避免 IndexOutOfBoundsException。
                            int alignedSize = Math.min(eventQueries.size(), eventDocs.size());
                            for (int idx = 0; idx < alignedSize; idx++) {
                                contentMap.put(eventQueries.get(idx), eventDocs.get(idx));
                            }
                        }

                        if (DeepSearchResponse.MESSAGE_TYPE_EXTEND.equals(searchResponse.getMessageType())) {
                            snapshotDeepSearchOutput(ctx, toolCallId, resultBuilder, "");
                            ctx.getPrinter().send(messageIdRef.get(), "deep_search", eventResponse,
                                    liveIdentity, digitalEmployee, false);
                        } else if (DeepSearchResponse.MESSAGE_TYPE_SEARCH.equals(searchResponse.getMessageType())) {
                            snapshotDeepSearchOutput(ctx, toolCallId, resultBuilder, "");
                            ctx.getPrinter().send(messageIdRef.get(), "deep_search", eventResponse,
                                    liveIdentity, digitalEmployee, false);
                            FileRequest fileRequest = FileRequest.builder()
                                    .requestId(ctx.fileScopeId())
                                    .fileName(searchResultFileName)
                                    .description("DeepSearch检索结果")
                                    .content(JSON.toJSONString(contentMap))
                                    .build();
                             fileArtifactUploader.upload(fileRequest, true, artifactSource);
                        } else if (DeepSearchResponse.MESSAGE_TYPE_CHAPTER_SUMMARY.equals(searchResponse.getMessageType())) {
                            snapshotDeepSearchOutput(ctx, toolCallId, resultBuilder, "");
                            ctx.getPrinter().send(messageIdRef.get(), "deep_search", eventResponse,
                                    liveIdentity, digitalEmployee, false);
                        } else if (DeepSearchResponse.MESSAGE_TYPE_REPORT.equals(searchResponse.getMessageType())) {
                            stringBuilderAll.append(searchResponse.getAnswer());
                            long now = System.currentTimeMillis();
                            long lastPush = lastReportPushAt.get();
                            if (lastPush == 0 || now - lastPush >= REPORT_PUSH_INTERVAL_MS) {
                                lastReportPushAt.set(now);
                                eventResponse.setAnswer(stringBuilderAll.toString());
                                snapshotDeepSearchOutput(
                                        ctx,
                                        toolCallId,
                                        resultBuilder,
                                        stringBuilderAll.toString()
                                );
                                ctx.getPrinter().send(messageIdRef.get(), "deep_search", eventResponse,
                                        liveIdentity, digitalEmployee, false);
                            }
                        }
                    } catch (Exception e) {
                        log.error("{} deep_search request error", ctx.getRequestId(), e);
                        if (!future.isDone()) {
                            future.completeExceptionally(e);
                        }
                        RemoteStreamSession active = streamSession.get();
                        if (active != null) {
                            active.cancel();
                        }
                    }
                }

                @Override
                public void onClosed() {
                    streamSession.set(null);
                    if (StringUtils.isNotBlank(stringBuilderAll)) {
                        resultBuilder.recordFinalAnswer(searchRequest.getQuery(), stringBuilderAll.toString());
                        resultRef.set(stringBuilderAll.toString());
                    }
                    saveFinalReportWithRetry(ctx, artifactSource, finalReportFileName,
                            stringBuilderAll.toString(), finalAnswerUploaded);
                    resultBuilder.setReportSaved(finalAnswerUploaded.get());
                    if (!future.isDone()) {
                        future.complete(resultBuilder.buildPayload(resultRef.get()));
                    }
                }

                @Override
                public void onFailure(Throwable throwable, Integer statusCode, String responseBody) {
                    streamSession.set(null);
                    saveFinalReportWithRetry(ctx, artifactSource, finalReportFileName,
                            stringBuilderAll.toString(), finalAnswerUploaded);
                    resultBuilder.setReportSaved(finalAnswerUploaded.get());
                    if (throwable == null && statusCode == null) {
                        if (!future.isDone()) {
                            future.complete(resultBuilder.buildPayload(resultRef.get()));
                        }
                        return;
                    }
                    log.error("{} deep_search on failure, statusCode={}, bodyLength={}",
                            ctx.getRequestId(), statusCode, StringUtils.length(responseBody), throwable);
                    if (!future.isDone()) {
                        future.completeExceptionally(throwable instanceof Exception
                                ? (Exception) throwable
                                : new RuntimeException(throwable));
                    }
                }
            });
            streamSession.set(session);
        } catch (Exception e) {
            log.error("{} deep_search request error", ctx.getRequestId(), e);
            future.completeExceptionally(e);
        }

        return future;
    }

    private void snapshotDeepSearchOutput(AgentContext ctx,
                                          String toolCallId,
                                          DeepSearchStructuredResultBuilder resultBuilder,
                                          String fallbackAnswer) {
        snapshotDeepSearchOutput(ctx, toolCallId, resultBuilder, fallbackAnswer, false);
    }

    private void snapshotDeepSearchOutput(AgentContext ctx,
                                          String toolCallId,
                                          DeepSearchStructuredResultBuilder resultBuilder,
                                          String fallbackAnswer,
                                          boolean reportFinal) {
        if (ctx == null
                || ctx.getExecutionRecorder() == null
                || ctx.getAgentRunState() == null
                || StringUtils.isBlank(toolCallId)) {
            return;
        }
        Long invocationId = ctx.getAgentRunState().resolveToolInvocationId(toolCallId);
        if (invocationId == null) {
            return;
        }
        ctx.getExecutionRecorder().snapshotToolInvocation(
                ToolInvocationSnapshotRecord.builder()
                        .toolInvocationId(invocationId)
                        .runId(ctx.getAgentRunState().getRunId())
                        .requestId(ctx.getRequestId())
                        .sessionId(ctx.getSessionId())
                        .toolCallId(toolCallId)
                        .toolName(getName())
                        .status(ExecutionLedgerConstants.STATUS_RUNNING)
                        .structuredOutput(resultBuilder.buildSnapshot(fallbackAnswer, reportFinal))
                        .build()
        );
    }

    private DeepSearchResponse canonicalEvent(String query,
                                              List<DeepSearchChapter> chapters,
                                              DeepSearchStage stage,
                                              DeepSearchResponse source) {
        DeepSearchResponse canonical = DeepSearchStageEventMapper.toResponse(query, chapters, stage);
        if (canonical == null) {
            return source;
        }
        canonical.setRequestId(source.getRequestId());
        canonical.setToolCallId(source.getToolCallId());
        return canonical;
    }

    /**
     * 最终报告必须落到当前会话真正的工作区并登记产物；只写文件服务的内部目录
     * 会让 workspace_read 与右侧文件树看不到报告，模型误以为落盘失败后重写简版。
     */
    private void saveFinalReportWithRetry(AgentContext ctx,
                                          ToolArtifactSource artifactSource,
                                          String fileName,
                                          String answer,
                                          AtomicBoolean uploaded) {
        if (uploaded.get() || StringUtils.isBlank(answer)) {
            return;
        }
        Path workspaceRoot = resolveWorkspaceRoot(ctx);
        if (workspaceRoot == null) {
            log.error("{} deep_search final report workspace root unavailable, file={}",
                    ctx.getRequestId(), fileName);
            return;
        }
        Path target = workspaceRoot.resolve(fileName).normalize();
        if (!target.startsWith(workspaceRoot)) {
            log.error("{} deep_search final report path escapes workspace, file={} root={}",
                    ctx.getRequestId(), fileName, workspaceRoot);
            return;
        }
        for (int attempt = 1; attempt <= 3 && !uploaded.get(); attempt++) {
            try {
                Files.createDirectories(target.getParent());
                Files.writeString(target, answer, StandardCharsets.UTF_8);
                WorkspaceFileRegistration.LocalFileRegistrationResult registration =
                        WorkspaceFileRegistration.registerLocalFile(
                                ctx,
                                fileName,
                                target,
                                "DeepSearch 研究报告",
                                false,
                                artifactSource
                        );
                if (registration != null && registration.isSuccess()) {
                    uploaded.set(true);
                    log.info("{} deep_search final report saved, attempt={} path={} size={}",
                            ctx.getRequestId(), attempt, target, answer.length());
                    return;
                }
                log.warn("{} deep_search final report register failed, attempt={} reason={}",
                        ctx.getRequestId(), attempt,
                        registration == null ? "null" : registration.getReason());
            } catch (Exception e) {
                log.warn("{} deep_search final report save error, attempt={}",
                        ctx.getRequestId(), attempt, e);
            }
        }
        log.error("{} deep_search final report save exhausted, answerLength={}",
                ctx.getRequestId(), answer.length());
    }

    private Path resolveWorkspaceRoot(AgentContext ctx) {
        if (ctx == null) {
            return null;
        }
        if (StringUtils.isNotBlank(ctx.getWorkspaceRoot())) {
            return Path.of(ctx.getWorkspaceRoot().trim()).toAbsolutePath().normalize();
        }
        String scopeId = ctx.fileScopeId();
        if (StringUtils.isBlank(scopeId)) {
            return null;
        }
        return WorkspacePaths.skillOutputSessionRoot(scopeId).toAbsolutePath().normalize();
    }

    /**
     * deep_search 失败时仍返回可解释 observation，避免主智能体拿到空结果。
     */
    private ToolResultPayload buildFailurePayload(String message) {
        return ToolResultPayload.failure(
                message,
                message,
                DeepSearchToolOutput.of("", message, null),
                message
        );
    }

}
