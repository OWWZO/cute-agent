package org.wwz.ai.domain.agent.memory;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.ArtifactRecord;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.entity.ToolInvocation;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.LlmControlTagSanitizer;
import org.wwz.ai.domain.agent.runtime.tool.workspace.AssetPlaceholderExpander;
import org.wwz.ai.domain.agent.runtime.tool.workspace.MaterializedSessionFile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作记忆兜底重放：只有账本、没有投影行时，从 llm/tool invocation 重建消息序列。
 *
 * <p>重放是<b>推导</b>，不是主链路：每个 step 的增量投影已经覆盖正常运行；
 * 本服务只服务「增量写彻底失败」和「历史脏数据」。</p>
 */
@Slf4j
@Service
public class WorkingMemoryReplayService {

    private static final String UNFINISHED_TOOL_RESULT = "（该工具调用在停止前未完成）";

    private final IExecutionLedgerReadRepository readRepository;
    private final IExecutionLedgerWriteRepository writeRepository;
    private final SessionWorkingMemoryService workingMemory;

    public WorkingMemoryReplayService(IExecutionLedgerReadRepository readRepository,
                                      IExecutionLedgerWriteRepository writeRepository,
                                      SessionWorkingMemoryService workingMemory) {
        this.readRepository = readRepository;
        this.writeRepository = writeRepository;
        this.workingMemory = workingMemory;
    }

    /**
     * 该 run 没有任何投影行时，从账本重放；已有增量投影则直接跳过。
     */
    public boolean replayIfMissing(String sessionId,
                                   String memoryScope,
                                   String requestId,
                                   Long runId,
                                   String entryAgent) {
        if (StringUtils.isBlank(sessionId) || runId == null) {
            return false;
        }
        try {
            if (workingMemory.hasMessagesForRun(runId)) {
                return false;
            }
            DialogueRun run = writeRepository.queryRunById(runId);
            if (run == null) {
                return false;
            }
            // 会话已经有更新的 run（例如用户停止后重新进入）：旧 run 的迟到结算
            // 不能再把过期内容追加到新 run 的记忆之后。
            if (hasNewerRun(run)) {
                log.info("skip working memory replay: session has newer run sessionId={} runId={}",
                        sessionId, runId);
                return false;
            }
            List<Message> messages = buildMessages(run);
            if (messages.isEmpty()) {
                return false;
            }
            String turnRequestId = StringUtils.defaultString(requestId) + ":run:" + runId;
            boolean persisted = workingMemory.appendTurnMessages(
                    sessionId, memoryScope, turnRequestId, runId, entryAgent, messages);
            if (persisted) {
                log.info("working memory replayed sessionId={} runId={} messages={}",
                        sessionId, runId, messages.size());
            }
            return persisted;
        } catch (Exception e) {
            log.warn("working memory replay failed sessionId={} runId={}", sessionId, runId, e);
            return false;
        }
    }

    private List<Message> buildMessages(DialogueRun run) {
        List<Message> messages = new ArrayList<>();
        if (StringUtils.isNotBlank(run.getQueryText())) {
            messages.add(Message.userMessage(resolveModelVisibleQuery(run), null));
        }
        List<LlmInvocation> invocations = readRepository.queryLlmInvocationsByRunId(run.getId());
        if (invocations == null || invocations.isEmpty()) {
            return messages;
        }
        Map<Long, List<ToolInvocation>> toolsByInvocation = groupTools(
                readRepository.queryToolInvocationsByRunId(run.getId()));
        for (LlmInvocation invocation : invocations) {
            if (invocation == null) {
                continue;
            }
            List<ToolInvocation> tools = toolsByInvocation.getOrDefault(
                    invocation.getId(), List.of());
            List<ToolCall> toolCalls = new ArrayList<>(tools.size());
            for (ToolInvocation tool : tools) {
                toolCalls.add(toToolCall(tool));
            }
            boolean hasText = StringUtils.isNotBlank(invocation.getResponseText())
                    || StringUtils.isNotBlank(invocation.getReasoningContent());
            if (!hasText && toolCalls.isEmpty()) {
                continue;
            }
            messages.add(Message.builder()
                    .role(RoleType.ASSISTANT)
                    // 续跑会把历史 invocation 重新喂给模型；控制标记留在上下文里
                    // 会让模型继续模仿脏格式，这里与回放展示共用同一份清洗。
                    .content(LlmControlTagSanitizer.sanitize(
                            StringUtils.defaultString(invocation.getResponseText())))
                    .reasoningContent(invocation.getReasoningContent())
                    .toolCalls(toolCalls.isEmpty() ? null : toolCalls)
                    .build());
            for (ToolInvocation tool : tools) {
                messages.add(Message.toolMessage(toolObservation(tool), tool.getToolCallId(), null));
            }
        }
        return messages;
    }

    /**
     * 工作记忆投影缺失时，从本轮 input artifact 元数据还原占位符绑定。
     * 新协议正文含占位符但账本缺绑定属于数据不完整，向上抛出由重放兜底整体跳过。
     */
    private String resolveModelVisibleQuery(DialogueRun run) {
        String query = run.getQueryText();
        if (!AssetPlaceholderExpander.hasPlaceholder(query)) {
            return query;
        }
        List<ArtifactRecord> artifacts = readRepository.queryArtifactsByRunId(run.getId());
        List<MaterializedSessionFile> files = artifacts == null
                ? List.of()
                : artifacts.stream()
                        .map(this::toMaterializedInputFile)
                        .filter(java.util.Objects::nonNull)
                        .toList();
        return AssetPlaceholderExpander.expand(query, files);
    }

    private MaterializedSessionFile toMaterializedInputFile(ArtifactRecord artifact) {
        if (artifact == null
                || !ExecutionLedgerConstants.ARTIFACT_ROLE_INPUT.equals(artifact.getArtifactRole())
                || StringUtils.isBlank(artifact.getMetadataJson())) {
            return null;
        }
        JSONObject metadata = JSON.parseObject(artifact.getMetadataJson());
        if (metadata == null) {
            return null;
        }
        Integer slot = metadata.getInteger("slot");
        if (slot == null || slot <= 0) {
            return null;
        }
        return new MaterializedSessionFile(
                artifact.getFileName(),
                metadata.getString("relativePath"),
                artifact.getMimeType(),
                artifact.getFileSize(),
                MaterializedSessionFile.Status.READY,
                null,
                slot,
                metadata.getString("assetKind")
        );
    }

    private boolean hasNewerRun(DialogueRun run) {
        if (StringUtils.isBlank(run.getSessionId()) || run.getId() == null) {
            return false;
        }
        List<DialogueRunView> runs = writeRepository.queryRunsBySessionId(run.getSessionId(), 50);
        if (runs == null || runs.isEmpty()) {
            return false;
        }
        for (DialogueRunView view : runs) {
            if (view != null && view.getId() != null && view.getId() > run.getId()) {
                return true;
            }
        }
        return false;
    }

    private static Map<Long, List<ToolInvocation>> groupTools(List<ToolInvocation> tools) {
        Map<Long, List<ToolInvocation>> grouped = new LinkedHashMap<>();
        if (tools == null) {
            return grouped;
        }
        for (ToolInvocation tool : tools) {
            if (tool == null || tool.getLlmInvocationId() == null) {
                continue;
            }
            grouped.computeIfAbsent(tool.getLlmInvocationId(), ignored -> new ArrayList<>()).add(tool);
        }
        return grouped;
    }

    private static ToolCall toToolCall(ToolInvocation tool) {
        return ToolCall.builder()
                .id(tool.getToolCallId())
                .type("function")
                .function(ToolCall.Function.builder()
                        .name(tool.getToolName())
                        .arguments(StringUtils.defaultString(tool.getInputJson(), "{}"))
                        .build())
                .build();
    }

    private static String toolObservation(ToolInvocation tool) {
        return StringUtils.firstNonBlank(
                tool.getToolResult(),
                tool.getModelContentJson() == null
                        ? null
                        : ModelContent.fromJsonLenient(tool.getModelContentJson()).text(),
                UNFINISHED_TOOL_RESULT);
    }
}
