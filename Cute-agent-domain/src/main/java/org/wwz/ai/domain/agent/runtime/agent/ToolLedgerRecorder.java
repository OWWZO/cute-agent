package org.wwz.ai.domain.agent.runtime.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerRunSupport;
import org.wwz.ai.domain.agent.ledger.model.ArtifactRecordCommand;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayTiming;
import org.wwz.ai.domain.agent.runtime.dto.File;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolCatalog;
import org.wwz.ai.domain.agent.runtime.tool.deferred.DeferredToolSource;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具调用的 Execution Ledger 写入：预登记、终态、产物。
 * <p>
 * 所有写入都以「有活跃 run」为闸门；缺少 runId 或 toolInvocationId 时静默跳过，
 * 避免写出无法结算的孤儿行。
 */
@Slf4j
final class ToolLedgerRecorder {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOOL_DESCRIPTION_KEY = "__toolDescription";
    private static final String MCP_SERVER_NAME_KEY = "__mcpServerName";

    private final BaseAgent agent;
    private final ToolTimingTracker timings;
    /**
     * MCP 展示元数据按工具名缓存。
     *
     * <p>终态帧到达时工具可能已从运行时注册表移除（冷却、刷新、ToolSearch 回收），
     * 若每次都回查注册表，同一行会从“高德地图”退化成归一化片段。元数据只随工具名变化，
     * 用工具名缓存既稳定又不需要按行保存。</p>
     */
    private final Map<String, McpToolInfo> mcpInfoCache = new ConcurrentHashMap<>();

    ToolLedgerRecorder(BaseAgent agent, ToolTimingTracker timings) {
        this.agent = agent;
        this.timings = timings;
    }

    /**
     * 为尚未登记的 tool call 预建账本行。
     * <p>
     * 已登记的沿用 {@link AgentRunState} 里的 ID，只把缺的部分交给 recorder，
     * 避免同一 toolCallId 重复建行。
     */
    Map<String, Long> ensureIds(Map<String, ToolDispatch> dispatches, List<ToolCall> commands) {
        AgentContext context = agent.getContext();
        if (context == null || context.getAgentRunState() == null || commands == null || commands.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> existing = new LinkedHashMap<>();
        List<ToolCall> missingCommands = new ArrayList<>();
        for (ToolCall command : commands) {
            if (command == null || StringUtils.isBlank(command.getId())) {
                continue;
            }
            Long existingInvocationId = context.getAgentRunState().resolveToolInvocationId(command.getId());
            if (existingInvocationId != null) {
                existing.put(command.getId(), existingInvocationId);
            } else {
                missingCommands.add(command);
            }
        }
        if (missingCommands.isEmpty()) {
            return existing;
        }
        Map<String, Long> created = preRegister(missingCommands, dispatches);
        if (existing.isEmpty()) {
            return created;
        }
        if (created.isEmpty()) {
            return existing;
        }
        existing.putAll(created);
        return existing;
    }

    /** 只建缺失的账本行，不合并已存在的 ID。 */
    Map<String, Long> preRegister(List<ToolCall> commands, Map<String, ToolDispatch> dispatches) {
        AgentContext context = agent.getContext();
        if (context == null || !context.hasActiveLedgerRun() || context.getAgentRunState() == null) {
            return Map.of();
        }
        Long llmInvocationId = context.getAgentRunState().getCurrentLlmInvocationId();
        if (llmInvocationId == null) {
            return Map.of();
        }
        // 只有确定要写账本时才启动计时；否则 finish 会提前返回，计时条目无人清理。
        timings.start(commands);
        List<ToolInvocationBatchStartRecord.Item> items = new ArrayList<>(commands.size());
        int dispatchIndex = 1;
        for (ToolCall command : commands) {
            // 空白 toolCallId 无法登记，也无法计时（timings.resolve 返回 null）；与 ensureIds 保持同样过滤。
            if (command == null
                    || StringUtils.isBlank(command.getId())
                    || command.getFunction() == null
                    || StringUtils.isBlank(command.getFunction().getName())) {
                continue;
            }
            ToolDispatch dispatch = dispatches == null ? null : dispatches.get(command.getId());
            String toolName = dispatch == null ? command.getFunction().getName() : dispatch.toolName;
            String rawInputJson = dispatch == null
                    ? ToolCallJson.normalize(command.getFunction().getArguments())
                    : dispatch.inputJson;
            String inputJson = enrichInput(toolName, rawInputJson);
            items.add(ToolInvocationBatchStartRecord.Item.builder()
                    .toolCallId(command.getId())
                    .parentToolCallId(context.getParentToolUseId())
                    .subAgentId(context.getSubAgentId())
                    .subAgentType(context.getSubAgentType())
                    .subAgentDescription(context.getSubAgentDescription())
                    .dispatchIndex(dispatchIndex++)
                    .toolName(toolName)
                    .toolProvider(providerOf(toolName))
                    .inputJson(inputJson)
                    .startedAt(timings.resolve(command).getStartedAt())
                    .build());
        }
        if (items.isEmpty()) {
            return Map.of();
        }
        ToolInvocationBatchStartRecord record = ToolInvocationBatchStartRecord.builder()
                .runId(context.getAgentRunState().getRunId())
                .requestId(ExecutionLedgerRunSupport.ledgerRequestId(context))
                .sessionId(context.getSessionId())
                .llmInvocationId(llmInvocationId)
                .agentName(agent.getName())
                .stepNo(agent.getCurrentStep())
                .items(items)
                .build();
        try {
            return context.getExecutionRecorder().createToolInvocations(record);
        } catch (RuntimeException e) {
            // 目录写失败会通过事务代理抛出；账本失败不能阻断后续工具执行与 SSE 收口。
            log.warn("tool ledger start failed, requestId={}, toolCount={}",
                    ExecutionLedgerRunSupport.ledgerRequestId(context), items.size(), e);
            if (context.getAgentRunState().isStrictLedgerWrites()) {
                throw new IllegalStateException(
                        "strict ledger write failed: createToolInvocations", e);
            }
            try {
                return context.getExecutionRecorder().createToolInvocationsWithoutTimeline(record);
            } catch (RuntimeException fallbackError) {
                log.warn("tool ledger start fallback failed, requestId={}, toolCount={}",
                        ExecutionLedgerRunSupport.ledgerRequestId(context), items.size(), fallbackError);
                return Map.of();
            }
        }
    }

    void finish(ToolCall command, ToolDispatch dispatch, ToolExecutionOutcome outcome) {
        AgentContext context = agent.getContext();
        if (context == null || !context.hasActiveLedgerRun() || context.getAgentRunState() == null || command == null) {
            return;
        }
        Long toolInvocationId = context.getAgentRunState().resolveToolInvocationId(command.getId());
        if (toolInvocationId == null) {
            return;
        }
        String toolName = dispatch == null || command.getFunction() == null
                ? (command.getFunction() == null ? null : command.getFunction().getName())
                : dispatch.toolName;
        ReplayTiming timing = outcome == null ? timings.resolve(command) : outcome.getTiming();
        LocalDateTime finishedAt = timing == null || timing.getFinishedAt() == null
                ? LocalDateTime.now()
                : timing.getFinishedAt();
        String modelContentJson = outcome == null || outcome.getModelContent() == null
                ? null
                : outcome.getModelContent().withoutBinary().toJson();
        int ledgerStatus = ToolExecutionPipeline.ledgerStatus(outcome);
        ToolInvocationFinishRecord record = ToolInvocationFinishRecord.builder()
                .toolInvocationId(toolInvocationId)
                .runId(context.getAgentRunState().getRunId())
                .requestId(ExecutionLedgerRunSupport.ledgerRequestId(context))
                .sessionId(context.getSessionId())
                .toolCallId(command.getId())
                .toolName(toolName)
                .status(ledgerStatus)
                .modelContentJson(modelContentJson)
                .toolResult(outcome == null ? null : outcome.getToolResult())
                .structuredOutput(outcome == null ? null : outcome.getStructuredOutput())
                .errorMsg(outcome == null ? null : outcome.getErrorMsg())
                .finishedAt(finishedAt)
                .build();
        try {
            context.getExecutionRecorder().finishToolInvocation(record);
        } catch (RuntimeException e) {
            log.warn("tool ledger finish failed, requestId={}, toolCallId={}",
                    ExecutionLedgerRunSupport.ledgerRequestId(context), command.getId(), e);
            if (context.getAgentRunState().isStrictLedgerWrites()) {
                throw new IllegalStateException(
                        "strict ledger write failed: finishToolInvocation", e);
            }
            try {
                context.getExecutionRecorder().finishToolInvocationWithoutTimeline(record);
            } catch (RuntimeException fallbackError) {
                log.warn("tool ledger finish fallback failed, requestId={}, toolCallId={}",
                        ExecutionLedgerRunSupport.ledgerRequestId(context), command.getId(), fallbackError);
            }
        }
    }

    void recordArtifacts(ToolCall command) {
        AgentContext context = agent.getContext();
        if (context == null || !context.hasActiveLedgerRun() || context.getAgentRunState() == null || command == null) {
            return;
        }
        Long toolInvocationId = context.getAgentRunState().resolveToolInvocationId(command.getId());
        if (toolInvocationId == null) {
            return;
        }
        List<ArtifactRecordCommand> artifactCommands = new ArrayList<>();
        for (var binding : context.getArtifactBindingsByToolCallId(command.getId())) {
            if (binding == null || binding.getSource() == null || binding.getFile() == null) {
                continue;
            }
            File file = binding.getFile();
            artifactCommands.add(ArtifactRecordCommand.builder()
                    .runId(context.getAgentRunState().getRunId())
                    .requestId(ExecutionLedgerRunSupport.ledgerRequestId(context))
                    .toolInvocationId(toolInvocationId)
                    .toolCallId(command.getId())
                    .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                    .visibility(binding.isInternalFile()
                            ? ExecutionLedgerConstants.VISIBILITY_INTERNAL
                            : ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                    .sourceType(ExecutionLedgerConstants.SOURCE_TYPE_TOOL_OUTPUT)
                    .sourceName(binding.getSource().getToolName())
                    .fileName(file.getFileName())
                    .storageKey(resolveStorageKey(file))
                    .downloadUrl(file.getOssUrl())
                    .previewUrl(file.getDomainUrl())
                    .fileSize(file.getFileSize() == null ? null : file.getFileSize().longValue())
                    .metadataJson(buildArtifactMetadata(file))
                    .build());
        }
        if (!artifactCommands.isEmpty()) {
            try {
                context.getExecutionRecorder().recordArtifacts(artifactCommands);
            } catch (RuntimeException e) {
                log.warn("tool artifact ledger write failed, requestId={}, toolCallId={}",
                        context.getRequestId(), command.getId(), e);
            }
        }
    }

    /** MCP（含延迟 MCP）与本地工具在账本里用不同 provider 区分。 */
    String providerOf(String toolName) {
        ToolCollection availableTools = agent.getAvailableTools();
        if (availableTools == null || StringUtils.isBlank(toolName)) {
            return ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL;
        }
        if (availableTools.getMcpToolMap() != null && availableTools.getMcpToolMap().containsKey(toolName)) {
            return ExecutionLedgerConstants.TOOL_PROVIDER_MCP;
        }
        DeferredToolCatalog catalog = availableTools.getDeferredToolCatalog();
        if (catalog != null) {
            var entry = catalog.get(toolName);
            if (entry != null && entry.getSource() == DeferredToolSource.MCP) {
                return ExecutionLedgerConstants.TOOL_PROVIDER_MCP;
            }
        }
        return ExecutionLedgerConstants.TOOL_PROVIDER_LOCAL;
    }

    /**
     * MCP 工具说明和服务可读名只存在于运行时注册表，账本行本身只保存工具名。
     * 预登记时把这两项写进 input 元数据，冷回放才能重建“调用详情”和正确的服务名，
     * 同时不让前端为了展示字段回头请求 MCP 注册表。
     */
    String enrichInput(String toolName, String inputJson) {
        McpToolInfo info = mcpToolInfo(toolName);
        if (info == null) {
            return inputJson;
        }
        try {
            Map<String, Object> input = StringUtils.isBlank(inputJson)
                    ? new LinkedHashMap<>()
                    : JSON.readValue(inputJson, Map.class);
            boolean changed = false;
            if (StringUtils.isNotBlank(info.getDesc())
                    && !input.containsKey(TOOL_DESCRIPTION_KEY)) {
                input.put(TOOL_DESCRIPTION_KEY, info.getDesc());
                changed = true;
            }
            if (StringUtils.isNotBlank(info.getServerName())
                    && !input.containsKey(MCP_SERVER_NAME_KEY)) {
                input.put(MCP_SERVER_NAME_KEY, info.getServerName());
                changed = true;
            }
            return changed ? JSON.writeValueAsString(input) : inputJson;
        } catch (Exception e) {
            log.debug("mcp tool display metadata skipped, tool={}, reason={}",
                    toolName, e.getMessage());
            return inputJson;
        }
    }

    private McpToolInfo mcpToolInfo(String toolName) {
        McpToolInfo cached = mcpInfoCache.get(toolName);
        if (cached != null) {
            return cached;
        }
        ToolCollection availableTools = agent.getAvailableTools();
        if (availableTools == null || StringUtils.isBlank(toolName)) {
            return null;
        }
        McpToolInfo info = availableTools.getMcpTool(toolName);
        if (info != null) {
            mcpInfoCache.put(toolName, info);
            return info;
        }
        DeferredToolCatalog catalog = availableTools.getDeferredToolCatalog();
        if (catalog == null) {
            return null;
        }
        var entry = catalog.get(toolName);
        if (entry == null || entry.getSource() != DeferredToolSource.MCP) {
            return null;
        }
        McpToolInfo resolved = entry.getMcpToolInfo();
        if (resolved != null) {
            mcpInfoCache.put(toolName, resolved);
        }
        return resolved;
    }

    private static String resolveStorageKey(File file) {
        if (file == null) {
            return "";
        }
        if (StringUtils.isNotBlank(file.getOriginOssUrl())) {
            return file.getOriginOssUrl();
        }
        if (StringUtils.isNotBlank(file.getOssUrl())) {
            return file.getOssUrl();
        }
        if (StringUtils.isNotBlank(file.getOriginDomainUrl())) {
            return file.getOriginDomainUrl();
        }
        if (StringUtils.isNotBlank(file.getDomainUrl())) {
            return file.getDomainUrl();
        }
        return StringUtils.defaultString(file.getFileName());
    }

    private static String buildArtifactMetadata(File file) {
        if (file == null) {
            return null;
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (StringUtils.isNotBlank(file.getDescription())) {
            metadata.put("description", file.getDescription());
        }
        if (StringUtils.isNotBlank(file.getOriginFileName())) {
            metadata.put("originFileName", file.getOriginFileName());
        }
        if (StringUtils.isNotBlank(file.getRelativePath())) {
            metadata.put("relativePath", file.getRelativePath());
        }
        if (StringUtils.isNotBlank(file.getOriginDomainUrl())) {
            metadata.put("originDomainUrl", file.getOriginDomainUrl());
        }
        if (metadata.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(metadata);
        } catch (Exception ignore) {
            return null;
        }
    }
}
