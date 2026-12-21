package org.wwz.ai.domain.agent.ledger.replay.projector.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.ArtifactView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamAccumulator;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayTiming;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolFileRef;
import org.wwz.ai.domain.agent.ledger.replay.ArtifactRelativePath;
import org.wwz.ai.domain.agent.ledger.replay.projector.ToolInvocationProjector;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactFormatter;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 工具调用历史回放投影基类。
 * <p>
 * 统一处理账本事实到前端 eventData 的外壳、artifact 合并、tool binding 和子 Agent 嵌套信息；
 * 具体工具只实现自身 payload 的解释，不直接读取数据库。
 */
@Slf4j
abstract class AbstractToolInvocationProjector implements ToolInvocationProjector {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** 需要保留独立 stage 子对象的专用卡类型，与实时打印器保持一致。 */
    private static final Set<String> STAGE_PAYLOAD_TYPES = Set.of(
            "deep_search",
            "browser"
    );

    protected String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    protected Map<String, Object> readMap(String text) {
        if (StringUtils.isBlank(text)) {
            return new LinkedHashMap<>();
        }
        try {
            return MAPPER.readValue(
                    text,
                    MAPPER.getTypeFactory().constructMapType(LinkedHashMap.class, String.class, Object.class)
            );
        } catch (Exception e) {
            log.warn("工具回放 JSON 解析失败，按空对象降级: text={}", StringUtils.abbreviate(text, 500), e);
            return new LinkedHashMap<>();
        }
    }

    protected List<Map<String, Object>> buildArtifactRefs(List<ArtifactView> artifacts) {
        if (CollectionUtils.isEmpty(artifacts)) {
            return List.of();
        }
        List<Map<String, Object>> refs = new ArrayList<>(artifacts.size());
        for (ArtifactView artifact : artifacts) {
            if (artifact == null) {
                continue;
            }
            Map<String, Object> ref = new LinkedHashMap<>();
            ref.put("resourceKey", StringUtils.defaultIfBlank(artifact.getStorageKey(), artifact.getFileName()));
            ref.put("name", artifact.getFileName());
            ref.put("previewUrl", artifact.getPreviewUrl());
            ref.put("downloadUrl", artifact.getDownloadUrl());
            ref.put("fileName", artifact.getFileName());
            ArtifactRelativePath.putOn(ref, artifact);
            ref.put("mimeType", artifact.getMimeType());
            ref.put("size", artifact.getFileSize());
            ref.put("missing", Boolean.FALSE);
            refs.add(ref);
        }
        return refs;
    }

    /**
     * 将 typed output 里的逻辑 fileRefs 与 artifact 账本中的稳定链接进行合并。
     */
    protected List<Map<String, Object>> mergeFileRefs(List<ToolFileRef> fileRefs, List<ArtifactView> artifacts) {
        List<Map<String, Object>> merged = copyToolFileRefs(fileRefs);
        if (CollectionUtils.isEmpty(artifacts)) {
            return merged;
        }
        if (merged.isEmpty()) {
            return copyArtifactInfos(artifacts);
        }
        enrichFromArtifacts(merged, artifacts);
        markMissingLinks(merged);
        return merged;
    }

    private List<Map<String, Object>> copyToolFileRefs(List<ToolFileRef> fileRefs) {
        List<Map<String, Object>> merged = new ArrayList<>();
        if (CollectionUtils.isEmpty(fileRefs)) {
            return merged;
        }
        for (ToolFileRef fileRef : fileRefs) {
            if (fileRef != null) {
                merged.add(toToolFileInfo(fileRef));
            }
        }
        return merged;
    }

    private List<Map<String, Object>> copyArtifactInfos(List<ArtifactView> artifacts) {
        List<Map<String, Object>> merged = new ArrayList<>();
        for (ArtifactView artifact : artifacts) {
            if (artifact != null) {
                merged.add(toArtifactInfo(artifact));
            }
        }
        return merged;
    }

    private void enrichFromArtifacts(List<Map<String, Object>> merged, List<ArtifactView> artifacts) {
        for (Map<String, Object> info : merged) {
            String fileName = String.valueOf(info.getOrDefault("fileName", ""));
            ArtifactView matched = artifacts.stream()
                    .filter(artifact -> artifact != null && StringUtils.equals(fileName, artifact.getFileName()))
                    .findFirst()
                    .orElse(null);
            if (matched == null) {
                continue;
            }
            info.putIfAbsent("downloadUrl", matched.getDownloadUrl());
            info.putIfAbsent("previewUrl", matched.getPreviewUrl());
            info.putIfAbsent("ossUrl", matched.getDownloadUrl());
            info.putIfAbsent("domainUrl", matched.getPreviewUrl());
            info.putIfAbsent("missing", Boolean.FALSE);
            ArtifactRelativePath.putOn(info, matched);
            if (matched.getFileSize() != null) {
                info.putIfAbsent("fileSize", matched.getFileSize());
            }
        }
    }

    private void markMissingLinks(List<Map<String, Object>> merged) {
        for (Map<String, Object> info : merged) {
            // String.valueOf(null) 会得到字面量 "null"，把「没有链接」误判成有链接。
            boolean hasPreview = hasTextValue(info.get("previewUrl"));
            boolean hasDownload = hasTextValue(info.get("downloadUrl"));
            if (!hasPreview && !hasDownload) {
                info.put("missing", Boolean.TRUE);
                info.putIfAbsent("missingReason", "artifact_not_found");
            } else {
                info.putIfAbsent("missing", Boolean.FALSE);
            }
        }
    }

    private boolean hasTextValue(Object value) {
        return value != null && StringUtils.isNotBlank(String.valueOf(value));
    }

    /**
     * 调用是否已落在非成功终态（失败/超时/停止/等待输入）。
     * <p>专用投影器必须先判它：结构化输出在成功和失败时可能是同一个类型，
     * 只看 output != null 会把失败回放成成功卡片。</p>
     */
    protected boolean isFailedInvocation(ToolInvocationView invocation) {
        return invocation != null
                && invocation.getStatus() != null
                && invocation.getStatus() != ExecutionLedgerConstants.STATUS_SUCCESS;
    }

    /**
     * 回退为通用 tool_result 投影。
     * <p>失败调用（或没有结构化输出的历史行）走这里，保证错误信息不会被专用卡片吞掉。</p>
     */
    protected List<ProjectedReplayEvent> projectAsToolResult(ToolInvocationView invocation,
                                                             List<ArtifactView> artifacts,
                                                             AgentStreamAccumulator state) {
        Map<String, Object> toolResult = new LinkedHashMap<>();
        toolResult.put("toolName", invocation == null ? null : invocation.getToolName());
        toolResult.put("toolParam", invocation == null ? Map.of() : readMap(invocation.getInputJson()));
        toolResult.put("toolResult", resolveReplayResultText(invocation));
        return List.of(buildTaskEvent(
                state,
                invocation,
                "tool_result",
                buildToolResultResponse(invocation, toolResult),
                buildArtifactRefs(artifacts)
        ));
    }

    /**
     * 通用回放的结果文本选择；需要保留结构化失败明细的工具可覆盖。
     */
    protected String resolveReplayResultText(ToolInvocationView invocation) {
        return resolveProjectedResultText(invocation);
    }

    /**
     * 失败优先展示 errorMsg（结构化错误码比 Error 前缀文本更有诊断价值），
     * 成功才取完整结果 JSON；历史行 toolResult 为 NULL 时回落到 modelContent。
     */
    protected static String resolveProjectedResultText(ToolInvocationView invocation) {
        if (invocation == null) {
            return "";
        }
        if (isFailedStatus(invocation.getStatus())) {
            return StringUtils.defaultIfBlank(invocation.getErrorMsg(), invocation.resolveResultText());
        }
        return invocation.resolveResultText();
    }

    private static boolean isFailedStatus(Integer status) {
        return status != null && status != ExecutionLedgerConstants.STATUS_SUCCESS;
    }

    protected ProjectedReplayEvent buildTaskEvent(AgentStreamAccumulator state,
                                                  ToolInvocationView invocation,
                                                  String logicalMessageType,
                                                  Map<String, Object> responsePayload,
                                                  List<Map<String, Object>> artifactRefs) {
        String taskId = state.getTaskId();
        String orderKey = taskId + ":" + logicalMessageType;
        return ProjectedReplayEvent.builder()
                .taskId(taskId)
                .taskOrder(state.getTaskOrder().getAndIncrement())
                .messageId(resolveMessageId(invocation, logicalMessageType))
                .messageType("task")
                .messageOrder(state.getAndIncrOrder(orderKey))
                .resultMap(responsePayload)
                .artifactRefs(CollectionUtils.isEmpty(artifactRefs) ? null : artifactRefs)
                .timing(resolveReplayTiming(invocation))
                .build();
    }

    protected Map<String, Object> buildStructuredToolResponse(ToolInvocationView invocation,
                                                              String logicalMessageType,
                                                              Map<String, Object> resultMap) {
        decorateToolPayload(resultMap, invocation);
        Map<String, Object> response = newToolReplayEnvelope(invocation, logicalMessageType);
        // 专用卡保留 stage 子对象；其余业务字段直接摊进信封顶层，不再产生 resultMap 嵌套。
        if (STAGE_PAYLOAD_TYPES.contains(logicalMessageType)) {
            response.put("stage", resultMap);
        } else {
            // 投影后的状态比账本原始 status 更具体，必须覆盖 envelope 的同名字段。
            resultMap.forEach(response::put);
        }
        // 内层 payload + 外层 envelope 都需要嵌套标签（对齐实时 SSE）
        mirrorNestingToOuter(response, invocation);
        return response;
    }

    protected Map<String, Object> buildToolResultResponse(ToolInvocationView invocation,
                                                          Map<String, Object> toolResult) {
        putToolBindingIfPresent(toolResult, invocation);
        Map<String, Object> response = newToolReplayEnvelope(invocation, "tool_result");
        response.put("toolResult", toolResult);
        mirrorNestingToOuter(response, invocation);
        return response;
    }

    /** 将嵌套标签同步到外层 envelope，供 resolveParentToolUseId 读取。 */
    private void mirrorNestingToOuter(Map<String, Object> response, ToolInvocationView invocation) {
        appendSubAgentNestingTags(response, invocation);
    }

    private Map<String, Object> newToolReplayEnvelope(ToolInvocationView invocation, String messageType) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("requestId", invocation == null ? null : invocation.getRequestId());
        response.put("messageId", resolveMessageId(invocation, messageType));
        // 身份必须留在信封层：只看 messageId 会让工具行退化成 item:call_x:tool_result，
        // 实时与回放拿不到同一个 rowId，卡片也无法按 toolCallId 复用。
        response.put("toolCallId", invocation == null ? null : invocation.getToolCallId());
        response.put("toolName", invocation == null ? null : invocation.getToolName());
        response.put("messageTime", resolveMessageTime(invocation));
        response.put("messageType", messageType);
        boolean running = invocation != null
                && Integer.valueOf(ExecutionLedgerConstants.STATUS_RUNNING).equals(invocation.getStatus());
        response.put("isFinal", !running);
        response.put("finish", !running);
        // 必须写出真实终态：前端 resolveTaskToolStatus 读不到 failed/error 时会兜底成 ok，
        // 于是「写入失败」的历史卡片刷新后变成「成功但内容为空」。
        // WAITING_INPUT 刻意不映射：HITL 卡片由专用 projector 决定自己的状态。
        String replayStatus = replayStatusOf(invocation == null ? null : invocation.getStatus());
        if (replayStatus != null) {
            response.put("status", replayStatus);
        }
        // 失败/超时把错误原文也带到信封上：前端错误态与 tooltip 都读这个字段。
        if (invocation != null && StringUtils.isNotBlank(invocation.getErrorMsg())) {
            response.put("errorMsg", invocation.getErrorMsg());
        }
        return response;
    }

    /**
     * 账本状态 → 前端线协议状态。
     * <p>超时归入 failed（前端只区分成功/失败/取消/运行中），
     * 用户停止映射为 cancelled，与实时链路保持一致。</p>
     */
    private static String replayStatusOf(Integer status) {
        if (status == null) {
            return null;
        }
        if (status == ExecutionLedgerConstants.STATUS_RUNNING) {
            return "running";
        }
        if (status == ExecutionLedgerConstants.STATUS_SUCCESS) {
            return "success";
        }
        if (status == ExecutionLedgerConstants.STATUS_FAILED
                || status == ExecutionLedgerConstants.STATUS_TIMEOUT) {
            return "failed";
        }
        if (status == ExecutionLedgerConstants.STATUS_STOPPED) {
            return "cancelled";
        }
        return null;
    }

    private void decorateToolPayload(Map<String, Object> target, ToolInvocationView invocation) {
        putToolBindingIfPresent(target, invocation);
        appendSubAgentNestingTags(target, invocation);
    }

    protected void putToolBindingIfPresent(Map<String, Object> resultMap, ToolInvocationView invocation) {
        if (resultMap == null || invocation == null) {
            return;
        }
        if (StringUtils.isNotBlank(invocation.getToolCallId())) {
            resultMap.put("toolCallId", invocation.getToolCallId());
        }
        if (StringUtils.isNotBlank(invocation.getToolName())) {
            resultMap.put("toolName", invocation.getToolName());
        }
    }

    /**
     * 还原子 Agent 嵌套标签，与 SubAgentPrinter / BaseAgentStreamEventHandler 实时契约一致。
     */
    protected void appendSubAgentNestingTags(Map<String, Object> target, ToolInvocationView invocation) {
        if (target == null || invocation == null) {
            return;
        }
        if (StringUtils.isNotBlank(invocation.getParentToolCallId())) {
            target.put("parentToolUseId", invocation.getParentToolCallId());
        }
        if (StringUtils.isNotBlank(invocation.getSubAgentId())) {
            target.put("subAgentId", invocation.getSubAgentId());
        }
        String subAgentType = invocation.getSubAgentType();
        if (StringUtils.isBlank(subAgentType) && StringUtils.startsWith(invocation.getAgentName(), "subagent:")) {
            subAgentType = StringUtils.removeStart(invocation.getAgentName(), "subagent:");
        }
        if (StringUtils.isNotBlank(subAgentType)) {
            target.put("subAgentType", subAgentType);
        }
        if (StringUtils.isNotBlank(invocation.getSubAgentDescription())) {
            target.put("subAgentDescription", invocation.getSubAgentDescription());
        }
        // 结构化身份是派发开始时写入的账本事实，优先级最高：
        // 子 Agent 运行期间 toolResult 仍为空，只靠回执 JSON 会让运行中/刷新后的卡片丢身份。
        putIfBlank(target, "childSessionId", invocation.getChildSessionId());
        putIfBlank(target, "childRequestId", invocation.getChildRequestId());
        // 旧数据没有结构化列，继续从回执 JSON 兜底。
        String resultText = invocation.resolveResultText();
        if (StringUtils.isBlank(resultText) || !resultText.contains("\"childSessionId\"")) {
            return;
        }
        Map<String, Object> observation = readObservation(resultText);
        putIfBlank(target, "childSessionId", observation.get("childSessionId"));
        putIfBlank(target, "childRequestId", observation.get("childRequestId"));
    }

    private Map<String, Object> readObservation(String text) {
        String trimmed = StringUtils.trimToEmpty(text);
        if (!trimmed.startsWith("{")) {
            return Map.of();
        }
        try {
            return MAPPER.readValue(
                    trimmed,
                    MAPPER.getTypeFactory().constructMapType(
                            LinkedHashMap.class, String.class, Object.class)
            );
        } catch (Exception e) {
            return Map.of();
        }
    }

    private void putIfBlank(Map<String, Object> target, String key, Object value) {
        if (target == null
                || value == null
                || StringUtils.isBlank(String.valueOf(value))
                || target.containsKey(key)) {
            return;
        }
        target.put(key, value);
    }

    protected String resolveMessageId(ToolInvocationView invocation, String suffix) {
        String base = invocation == null ? null : invocation.getToolCallId();
        if (StringUtils.isBlank(base)) {
            base = invocation == null ? null : invocation.getToolName();
        }
        if (StringUtils.isBlank(base)) {
            base = "history-tool";
        }
        return StringUtils.isBlank(suffix) ? base : base + ":" + suffix;
    }

    protected String resolveMessageTime(ToolInvocationView invocation) {
        if (invocation == null) {
            return String.valueOf(System.currentTimeMillis());
        }
        if (invocation.getFinishedAt() != null) {
            return String.valueOf(invocation.getFinishedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
        }
        if (invocation.getStartedAt() != null) {
            return String.valueOf(invocation.getStartedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
        }
        return String.valueOf(System.currentTimeMillis());
    }

    protected ReplayTiming resolveReplayTiming(ToolInvocationView invocation) {
        if (invocation == null) {
            return null;
        }
        java.time.LocalDateTime startedAt = invocation.getStartedAt();
        java.time.LocalDateTime finishedAt = invocation.getFinishedAt();
        Long durationMs = invocation.getDurationMs();
        String source = ReplayTiming.SOURCE_LEDGER;
        if (durationMs == null && startedAt != null && finishedAt != null) {
            durationMs = Duration.between(startedAt, finishedAt).toMillis();
            source = ReplayTiming.SOURCE_INFERRED;
        }
        if (startedAt == null && finishedAt == null && durationMs == null) {
            return null;
        }
        return ReplayTiming.builder()
                .startedAt(startedAt)
                .finishedAt(finishedAt)
                .durationMs(durationMs)
                .source(source)
                .build();
    }

    private Map<String, Object> toArtifactInfo(ArtifactView artifact) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("fileName", artifact.getFileName());
        info.put("downloadUrl", artifact.getDownloadUrl());
        info.put("previewUrl", artifact.getPreviewUrl());
        info.put("ossUrl", artifact.getDownloadUrl());
        info.put("domainUrl", artifact.getPreviewUrl());
        info.put("missing", Boolean.FALSE);
        ArtifactRelativePath.putOn(info, artifact);
        if (artifact.getFileSize() != null) {
            info.put("fileSize", artifact.getFileSize());
        }
        return info;
    }

    private Map<String, Object> toToolFileInfo(ToolFileRef fileRef) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("fileName", StringUtils.defaultString(fileRef.getFileName()));
        String relativePath = ToolArtifactFormatter.normalizeWorkspacePath(fileRef.getRelativePath());
        if (StringUtils.isNotBlank(relativePath)) {
            info.put("relativePath", relativePath);
            info.put("originFileName", relativePath);
        }
        if (StringUtils.isNotBlank(fileRef.getDownloadUrl())) {
            info.put("downloadUrl", fileRef.getDownloadUrl());
        }
        if (StringUtils.isNotBlank(fileRef.getPreviewUrl())) {
            info.put("previewUrl", fileRef.getPreviewUrl());
        }
        if (StringUtils.isNotBlank(fileRef.getOssUrl())) {
            info.put("ossUrl", fileRef.getOssUrl());
        }
        if (StringUtils.isNotBlank(fileRef.getDomainUrl())) {
            info.put("domainUrl", fileRef.getDomainUrl());
        }
        info.put("missing", Boolean.FALSE);
        if (fileRef.getFileSize() != null) {
            info.put("fileSize", fileRef.getFileSize());
        }
        return info;
    }
}
