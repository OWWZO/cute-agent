package org.wwz.ai.application.agent.conversation;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.conversation.display.ToolDisplayProjector;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.timeline.StreamPayloadResolver;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemView;
import org.wwz.ai.domain.agent.runtime.llm.LlmControlTagSanitizer;
import org.wwz.ai.domain.agent.runtime.dto.CodeInterpreterResponse;
import org.wwz.ai.domain.agent.runtime.dto.File;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolNameAliases;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 账本时间线项 → 会话展示行。
 *
 * <p>这是 row 的唯一映射入口：实时帧与冷回放都必须经过这里，
 * 不允许上游再各写一套“这一行是什么”。</p>
 */
@Slf4j
public final class ConversationRowMapper {
    private static final String UNKNOWN_LOGICAL_TYPE = "unknown";

    /**
     * 展示元数据由外层工具帧注入；实时帧的 {@code toolResult} 内层会覆盖同名字段，
     * 这里显式回填，保证实时卡片与刷新后的账本投影一致。
     */
    private static final List<String> DISPLAY_METADATA_KEYS = List.of(
            "__toolDescription", "__mcpServerName");

    /**
     * 历史数据兜底：早期 file 事件没有 {@code fileListOnly}，也没有 toolCallId，
     * 只能按工具身份识别为“执行过程文件”。新代码禁止往这里加名字。
     */
    private static final Set<String> LEGACY_INDEX_ONLY_FILE_TOOL_NAMES = Set.of(
            "run_sql",
            "workspace_write",
            "workspace_edit",
            "code_interpreter",
            "code_execution",
            "data_analysis",
            "browser",
            "agent_browser",
            "host_cli",
            "bash",
            "code_mode",
            "image_generation"
    );

    /** code_mode 内部调用登记为 code_mode.browser / code_mode.host。 */
    private static final String CODE_MODE_TOOL_PREFIX = "code_mode.";

    /** 每个 run 在会话排序里的区间宽度；run id 单调递增，作为高位天然稳定。 */
    static final long ORDER_KEY_RUN_WIDTH = 1_000_000L;

    /**
     * 这些事件是传输/运维噪音，不构成用户可见的一行。
     * 保留它们会让每轮都多出 heartbeat、follow_idle 之类空行。
     */
    private static final Set<String> NON_RENDERABLE_LOGICAL_TYPES = Set.of(
            "heartbeat",
            "follow_pending",
            "follow_idle",
            "stream_settle",
            "context_usage",
            "ui_tree",
            "ui_patch",
            "user_brief",
            "user_inject",
            "llm_retry",
            "task",
            // progress 是已有派发行的运行态补丁，不是独立事实。
            // 让它成行会在子会话里长出一张没有 childSessionId 的“幽灵派发卡”。
            "subagent_progress",
            // 目录行可能只有 itemId/kind/status；没有可识别类型时显式跳过，
            // 不能把 null 传进 Set.contains 打断整条会话投影。
            UNKNOWN_LOGICAL_TYPE
    );

    /** 仍由旧专用组件渲染、需要额外 stage 载荷的工具类型。 */
    private static final Set<String> SPECIALIZED_TOOL_TYPES = Set.of(
            "deep_search",
            "browser"
    );

    private ConversationRowMapper() {
    }

    /**
     * 把一个 run 的时间线项映射成展示行。
     *
     * @param turnId 用户可见轮次；续跑 run 与触发它的那一轮共享
     */
    public static List<ConversationRow> mapRun(String turnId,
                                               DialogueRunView run,
                                               List<TimelineItemView> items) {
        if (run == null || StringUtils.isBlank(run.getRequestId())) {
            return List.of();
        }
        String runId = run.getRequestId();
        ConversationRowStatus runStatus = ConversationRowStatus.fromRunStatus(run.getStatus());
        long orderBase = orderBase(run);
        String timestamp = iso(run.getFinishedAt() != null ? run.getFinishedAt() : run.getStartedAt());

        List<ConversationRow> rows = new ArrayList<>();
        String finalSummary = terminalSummary(run);
        int position = 0;
        for (TimelineItemView item : items == null ? List.<TimelineItemView>of() : items) {
            position++;
            ConversationRow row;
            try {
                row = mapItem(turnId, runId, run.getSessionId(), runStatus,
                        orderBase + position, timestamp, item, finalSummary);
            } catch (RuntimeException e) {
                // 时间线是展示投影：单条坏数据只能丢这一条，不能把整个会话行流打成 500。
                log.warn("conversation row mapping skipped itemId={} runId={}",
                        item == null ? null : item.getItemId(), runId, e);
                row = null;
            }
            if (row != null) {
                rows.add(row);
            }
        }
        return dropIndexOnlyFileArtifacts(rows);
    }

    /**
     * 解析一个已收口轮次的唯一终答行。
     *
     * <p>只认关闭 run 自己的正文：更早 run 的 {@code run:*:final} 只是过程段。
     * 优先 {@code run:<closingRunId>:final} 的规范身份，其次取 orderKey 最大的
     * {@code phase=final} 助手行。</p>
     */
    public static String resolveTurnConclusionRowId(List<ConversationRow> rows,
                                                    String closingRunId) {
        if (rows == null || rows.isEmpty() || StringUtils.isBlank(closingRunId)) {
            return null;
        }
        String canonicalId = "run:" + closingRunId + ":final";
        ConversationRow best = null;
        for (ConversationRow row : rows) {
            if (row == null
                    || row.getKind() != ConversationRowKind.ASSISTANT_TEXT
                    || row.getPayload() == null
                    || StringUtils.isBlank(String.valueOf(row.getPayload().get("text")))
                    || !StringUtils.equals(row.getRunId(), closingRunId)) {
                continue;
            }
            if (StringUtils.equals(row.getRowId(), canonicalId)) {
                return canonicalId;
            }
            if (!"final".equalsIgnoreCase(
                    String.valueOf(row.getPayload().get("phase")))) {
                continue;
            }
            if (best == null || row.getOrderKey() > best.getOrderKey()) {
                best = row;
            }
        }
        return best == null ? null : best.getRowId();
    }

    /**
     * 同一 turn 只有终答行保留 {@code phase=final}。
     *
     * @param conclusionRowId 轮次头下发的唯一终答行；为空时全部降级
     * @return 被降级的行数
     */
    public static int demoteNonConclusionFinals(List<ConversationRow> rows,
                                                String conclusionRowId) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        int demoted = 0;
        for (ConversationRow row : rows) {
            if (row == null
                    || row.getKind() != ConversationRowKind.ASSISTANT_TEXT
                    || row.getPayload() == null
                    || StringUtils.equals(row.getRowId(), conclusionRowId)) {
                continue;
            }
            Object phase = row.getPayload().get("phase");
            if (!"final".equalsIgnoreCase(String.valueOf(phase))) {
                continue;
            }
            row.getPayload().put("phase", "intermediate");
            demoted++;
        }
        return demoted;
    }

    /**
     * 产物行是否应该被丢弃，只看“它是不是某个工具执行过程的一部分”。
     *
     * <p>不再维护工具名黑名单：只要同轮存在对应的 tool_call 行，artifact 就是该工具的
     * 执行细节，展示入口在工具卡/助手正文/文件树，不能另起一张文件卡。只有找不到父工具卡
     * 的纯文件产物（用户上传、系统落盘）才保留。</p>
     */
    private static List<ConversationRow> dropIndexOnlyFileArtifacts(List<ConversationRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return rows;
        }
        Set<String> toolCallIds = rows.stream()
                .filter(row -> row.getKind() == ConversationRowKind.TOOL_CALL)
                .map(row -> payloadText(row, "toolCallId"))
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.toSet());
        rows.removeIf(row -> row.getKind() == ConversationRowKind.ARTIFACT
                && isIndexOnlyArtifactRow(row, toolCallIds));
        return rows;
    }

    private static boolean isIndexOnlyArtifactRow(ConversationRow row,
                                                  Set<String> toolCallIds) {
        Object fileListOnly = row.getPayload() == null
                ? null
                : row.getPayload().get("fileListOnly");
        if (Boolean.TRUE.equals(fileListOnly)
                || (fileListOnly != null && "true".equalsIgnoreCase(String.valueOf(fileListOnly)))) {
            return true;
        }
        if (Boolean.FALSE.equals(fileListOnly)
                || (fileListOnly != null && "false".equalsIgnoreCase(String.valueOf(fileListOnly)))) {
            // 显式 fileListOnly=false 是可渲染产物，不能因为挂在工具卡下被收口误丢。
            return false;
        }
        String parentToolCallId = parentToolCallId(row.getParentRowId());
        if (parentToolCallId != null && toolCallIds.contains(parentToolCallId)) {
            return true;
        }
        String payloadToolCallId = payloadText(row, "toolCallId");
        if (StringUtils.isNotBlank(payloadToolCallId)
                && toolCallIds.contains(payloadToolCallId)) {
            return true;
        }
        // 历史数据：既没有父关系，也没有 toolCallId，只能按工具身份兜底。
        return isLegacyIndexOnlyToolName(payloadText(row, "toolName"));
    }

    private static boolean isLegacyIndexOnlyToolName(String rawToolName) {
        String normalized = ToolNameAliases.canonicalize(StringUtils.trimToEmpty(rawToolName))
                .toLowerCase(java.util.Locale.ROOT);
        return LEGACY_INDEX_ONLY_FILE_TOOL_NAMES.contains(normalized)
                || normalized.startsWith(CODE_MODE_TOOL_PREFIX);
    }

    private static String parentToolCallId(String parentRowId) {
        if (StringUtils.startsWith(parentRowId, "tool:")) {
            return StringUtils.substringAfter(parentRowId, "tool:");
        }
        if (StringUtils.startsWith(parentRowId, "tool_call:")) {
            return StringUtils.substringAfter(parentRowId, "tool_call:");
        }
        return null;
    }

    private static String payloadText(ConversationRow row, String field) {
        if (row.getPayload() == null) {
            return null;
        }
        Object value = row.getPayload().get(field);
        return value == null ? null : String.valueOf(value);
    }

    /**
     * 单个时间线项 → 一行。实时帧与冷回放共用这一个入口，不允许两套映射。
     *
     * @return 该项不构成用户可见行时返回 {@code null}
     */
    public static ConversationRow mapItem(String turnId,
                                          String runId,
                                          String sessionId,
                                          ConversationRowStatus runStatus,
                                          long orderKey,
                                          String timestamp,
                                          TimelineItemView item) {
        return mapItem(turnId, runId, sessionId, runStatus, orderKey, timestamp, item, null);
    }

    private static ConversationRow mapItem(String turnId,
                                           String runId,
                                           String sessionId,
                                           ConversationRowStatus runStatus,
                                           long orderKey,
                                           String timestamp,
                                           TimelineItemView item,
                                           String runFinalSummary) {
        if (item == null || StringUtils.isBlank(item.getItemId())) {
            return null;
        }
        if (isRunFinalItem(item)) {
            // run-final 的身份来自 itemId/kind/phase，不依赖 eventData.messageType。
            // 停止竞态下目录行可能没有对应 result 事件，这里用 run 终态摘要补齐。
            return mapRunFinalRow(turnId, runId, sessionId, runStatus, orderKey, timestamp,
                    item, runFinalSummary);
        }
        Map<String, Object> eventData = eventData(item);
        String logicalType = logicalType(eventData);
        if (NON_RENDERABLE_LOGICAL_TYPES.contains(logicalType)) {
            return null;
        }
        ConversationRowKind kind = promoteDispatchToSubagent(resolveKind(item), item, eventData);
        if (kind == ConversationRowKind.ARTIFACT
                && (isFileListOnly(eventData) || isLegacyIndexOnlyFileEvent(eventData))) {
            // 索引型 file 事件只同步文件目录，不能落成时间线文件卡。
            // 新事件统一带 fileListOnly=true；没有该字段的旧数据才按工具身份兜底。
            return null;
        }
        Map<String, Object> payload = payloadOf(kind, item, eventData);
        if (kind == ConversationRowKind.SUBAGENT && !hasDispatchIdentity(payload)) {
            // SUBAGENT 行必须能回答“这次派发是谁触发的、子会话在哪”。
            // 没有 toolCallId / childSessionId 的行只是进度或损坏数据，
            // 不能进入时间线变成一张点不开的卡片。
            return null;
        }
        if (kind == ConversationRowKind.TOOL_CALL && !hasToolIdentity(item, payload)) {
            // 没有名字、没有 toolCallId、也没有结果的工具行没有可渲染的事实，
            // 只会变成一排“tool”空壳。等 tool_call/tool_result 再成卡。
            return null;
        }
        return buildRow(turnId, runId, sessionId, runStatus, orderKey, timestamp, item, kind, payload);
    }

    private static boolean hasDispatchIdentity(Map<String, Object> payload) {
        return StringUtils.isNotBlank(payloadTextValue(payload.get("toolCallId")))
                || StringUtils.isNotBlank(payloadTextValue(payload.get("childSessionId")));
    }

    private static String payloadTextValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static ConversationRow mapRunFinalRow(String turnId,
                                                  String runId,
                                                  String sessionId,
                                                  ConversationRowStatus runStatus,
                                                  long orderKey,
                                                  String timestamp,
                                                  TimelineItemView item,
                                                  String runFinalSummary) {
        StreamPayloadResolver.Resolved resolved =
                StreamPayloadResolver.resolve(eventData(item));
        String text = firstRawText(
                resolved.text("result", "delta", "taskSummary", "responseAll"),
                item.getDelta());
        if (StringUtils.isBlank(text)) {
            text = runFinalSummary;
        }
        if (StringUtils.isBlank(text)) {
            // 没有正文的 final 目录行明确按不可渲染处理，不能交给 Set.contains(null) 炸掉。
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        // 旧账本的终答可能带供应商模板标记，行映射是最后一道展示入口，
        // 这里再洗一次，保证刷新后结论卡与 $$$ 文件段能正常解析。
        payload.put("text", LlmControlTagSanitizer.sanitize(text));
        payload.put("phase", "final");
        payload.put("format", "markdown");
        return buildRow(turnId, runId, sessionId, runStatus, orderKey, timestamp,
                item, ConversationRowKind.ASSISTANT_TEXT, payload);
    }

    private static ConversationRow buildRow(String turnId,
                                            String runId,
                                            String sessionId,
                                            ConversationRowStatus runStatus,
                                            long orderKey,
                                            String timestamp,
                                            TimelineItemView item,
                                            ConversationRowKind kind,
                                            Map<String, Object> payload) {
        ConversationRow row = ConversationRow.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .rowId(item.getItemId())
                .entityId(item.getItemId())
                .sessionId(sessionId)
                .runId(runId)
                .turnId(turnId)
                .assistantResponseId(assistantResponseId(kind, item.getItemId()))
                .kind(kind)
                .status(resolveStatus(item, runStatus))
                .orderKey(orderKey)
                .parentRowId(item.getParentItemId())
                .createdAt(timestamp)
                .updatedAt(timestamp)
                .payload(payload)
                .build();
        if (kind == ConversationRowKind.SUBAGENT
                && isNonTerminalSubAgentPhase(payload.get("subAgentPhase"))
                && row.getStatus() == ConversationRowStatus.COMPLETED) {
            // 后台 Agent 的 tool_result 是 async_launched ACK，不代表子 Agent 已终态。
            // 冷回放里 tool_result 行默认被收成 COMPLETED，这里按观察载荷恢复运行态。
            row.setStatus(ConversationRowStatus.RUNNING);
        }
        return row;
    }

    private static boolean isRunFinalItem(TimelineItemView item) {
        String itemId = StringUtils.defaultString(item.getItemId());
        return itemId.startsWith("run:") && itemId.endsWith(":final");
    }

    private static String resolveToolCallStatus(String itemStatus,
                                                boolean argsStreaming,
                                                boolean failed) {
        if (argsStreaming) {
            return "inputStreaming";
        }
        if ("WAITING_INPUT".equalsIgnoreCase(itemStatus)) {
            return "pendingApproval";
        }
        if ("CANCELLED".equalsIgnoreCase(itemStatus)) {
            return "cancelled";
        }
        if (failed || "FAILED".equalsIgnoreCase(itemStatus)) {
            return "error";
        }
        if ("RUNNING".equalsIgnoreCase(itemStatus)) {
            return "running";
        }
        return "success";
    }

    private static String terminalSummary(DialogueRunView run) {
        if (run == null) {
            return null;
        }
        if (Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED).equals(run.getStatus())
                && ConversationRunOutcomes.isMissingAnswer(run.getFinalSummaryText())) {
            return ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY;
        }
        if (StringUtils.isNotBlank(run.getFinalSummaryText())) {
            return run.getFinalSummaryText();
        }
        if (Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED).equals(run.getStatus())) {
            return ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY;
        }
        return null;
    }

    private static boolean hasToolIdentity(TimelineItemView item, Map<String, Object> payload) {
        // 一张可读工具卡需要两件事：可读的名字，以及稳定的工具身份。
        // tool_call_delta 草稿只有名字、没有 toolCallId/streamToolKey 时，
        // 下一次增量还会生成新行，必须先等稳定身份落库再成卡。
        boolean named = payload.get("toolName") != null
                || payload.get("toolInvocationId") != null;
        if (!named) {
            return false;
        }
        return payload.get("toolCallId") != null
                || payload.get("streamToolKey") != null
                || payload.get("toolInvocationId") != null
                || StringUtils.startsWith(item.getItemId(), "tool:");
    }

    private static boolean isFileListOnly(Map<String, Object> eventData) {
        Object value = StreamPayloadResolver.resolve(eventData).flattened().get("fileListOnly");
        return Boolean.TRUE.equals(value)
                || (value != null && "true".equalsIgnoreCase(String.valueOf(value)));
    }

    /**
     * 旧数据没有 {@code fileListOnly}：按工具身份识别索引型文件事件。
     * 新事件必须显式带 {@code fileListOnly=true}，不依赖这条兜底。
     */
    private static boolean isLegacyIndexOnlyFileEvent(Map<String, Object> eventData) {
        StreamPayloadResolver.Resolved resolved = StreamPayloadResolver.resolve(eventData);
        if (resolved.flattened().containsKey("fileListOnly")) {
            // 新事件显式声明是否只进文件目录：true 由 isFileListOnly 处理，
            // false 是可渲染产物，都不再走旧工具名兜底。
            return false;
        }
        // 与 mapRun 收口口径一致：旧数据里 legacy 工具的 file 事件是执行细节，
        // 实时路径也不能另起一张文件卡（否则刷新前后行集合不一致）。
        return isLegacyIndexOnlyToolName(resolved.text("toolName"));
    }

    /**
     * run 数据库 id → 排序号段基址。冷回放与实时投影共用同一公式：
     * {@code orderKey = runDbId × 10⁶ + run 内位置}，轮头/用户输入
     * 占用 {@code base-2/base-1}。两条链路同尺，混排才不会错序。
     *
     * @return 基址；id 无效时返回 0（调用方走临时号段兜底）
     */
    static long orderBaseForRunDbId(Long id) {
        if (id != null && id > 0 && id < Long.MAX_VALUE / ORDER_KEY_RUN_WIDTH) {
            return id * ORDER_KEY_RUN_WIDTH;
        }
        return 0L;
    }

    static long orderBase(DialogueRunView run) {
        long base = orderBaseForRunDbId(run == null ? null : run.getId());
        if (base > 0) {
            return base;
        }
        LocalDateTime startedAt = run == null ? null : run.getStartedAt();
        return startedAt == null
                ? 0L
                : Math.max(0L, startedAt.toInstant(java.time.ZoneOffset.UTC).toEpochMilli() % ORDER_KEY_RUN_WIDTH);
    }

    private static ConversationRowKind resolveKind(TimelineItemView item) {
        String itemId = StringUtils.defaultString(item.getItemId());
        if (itemId.startsWith("hitl:")) {
            return ConversationRowKind.HITL;
        }
        if (itemId.startsWith("subagent:")) {
            return ConversationRowKind.SUBAGENT;
        }
        if (itemId.startsWith("artifact:")) {
            return ConversationRowKind.ARTIFACT;
        }
        if (itemId.startsWith("plan:")) {
            return ConversationRowKind.PLAN;
        }
        if (itemId.startsWith("tool:")) {
            return ConversationRowKind.TOOL_CALL;
        }
        if (itemId.startsWith("llm:") && itemId.endsWith(":reasoning")) {
            return ConversationRowKind.REASONING;
        }
        return switch (StringUtils.defaultString(item.getKind())) {
            case "REASONING" -> ConversationRowKind.REASONING;
            case "TOOL_CALL" -> ConversationRowKind.TOOL_CALL;
            case "ARTIFACT" -> ConversationRowKind.ARTIFACT;
            case "PLAN" -> ConversationRowKind.PLAN;
            case "HITL" -> ConversationRowKind.HITL;
            case "SUBAGENT" -> ConversationRowKind.SUBAGENT;
            case "SYSTEM_NOTICE" -> ConversationRowKind.SYSTEM_NOTICE;
            default -> ConversationRowKind.ASSISTANT_TEXT;
        };
    }

    /**
     * 行状态单向收口：run 已终态时，残留的 RUNNING 行必须跟着终态，
     * 否则刷新后会看到“跑完了但工具卡还在转”。
     */
    private static ConversationRowStatus resolveStatus(TimelineItemView item,
                                                       ConversationRowStatus runStatus) {
        ConversationRowStatus status = ConversationRowStatus.fromWire(item.getStatus());
        if (status == ConversationRowStatus.RUNNING && runStatus.terminal()) {
            return runStatus;
        }
        return status;
    }

    private static String assistantResponseId(ConversationRowKind kind, String itemId) {
        if (kind == ConversationRowKind.REASONING) {
            return StringUtils.removeEnd(itemId, ":reasoning");
        }
        if (kind != ConversationRowKind.ASSISTANT_TEXT) {
            return null;
        }
        if (itemId.startsWith("run:") && itemId.endsWith(":final")) {
            return StringUtils.removeEnd(StringUtils.removeStart(itemId, "run:"), ":final");
        }
        return itemId;
    }

    private static Map<String, Object> payloadOf(ConversationRowKind kind,
                                                 TimelineItemView item,
                                                 Map<String, Object> eventData) {
        StreamPayloadResolver.Resolved resolved = StreamPayloadResolver.resolve(eventData);
        // 工具卡字段可能在 eventData.toolResult、resultMap.toolResult 或再嵌一层；
        // 统一按候选视图读取，不能只认某一条链，否则工具卡只剩“tool”空壳。
        List<Map<String, Object>> toolViews = toolViews(resolved);
        Map<String, Object> payload = new LinkedHashMap<>();

        switch (kind) {
            case ASSISTANT_TEXT -> {
                payload.put("text", firstRawText(
                        resolved.text("result", "delta", "taskSummary", "responseAll"),
                        item.getDelta()));
                payload.put("phase", StringUtils.lowerCase(
                        StringUtils.defaultIfBlank(item.getPhase(), "intermediate")));
                payload.put("format", "markdown");
            }
            case REASONING -> payload.put("text", firstRawText(
                    resolved.text("reasoningContent"), item.getDelta()));
            case TOOL_CALL -> {
                String cardType = resolved.logicalType();
                String toolName = firstText(firstValueFrom(toolViews, "toolName"));
                Map<String, Object> deepSearchStage = null;
                if (!SPECIALIZED_TOOL_TYPES.contains(cardType)
                        && "deep_search".equals(toolName)
                        && StringUtils.isBlank(firstText(
                                item.getErrorMsg(),
                                firstValueFrom(toolViews, "errorMsg", "error")))) {
                    // deep_search 的实时阶段帧是瞬时事件，目录行只有 tool_call/tool_result。
                    // 这里按工具身份补一张最小阶段卡，实时与刷新后才不会退化成普通工具行。
                    deepSearchStage = deepSearchStage(item, toolViews);
                    if (deepSearchStage != null) {
                        cardType = "deep_search";
                    }
                }
                String toolCallId = firstText(firstValueFrom(toolViews, "toolCallId"));
                putIfPresent(payload, "toolCallId", toolCallId);
                putIfPresent(payload, "streamToolKey",
                        firstValueFrom(toolViews, "streamToolKey"));
                putIfPresent(payload, "toolName",
                        firstValueFrom(toolViews, "toolName", "displayName"));
                Object inputValue = firstValueFrom(
                        toolViews, "toolParam", "input", "arguments");
                inputValue = withDisplayMetadata(inputValue, toolViews);
                Object outputValue = firstValueFrom(
                        toolViews, "toolResult", "result", "output");
                Object artifactsValue = firstNonNull(
                        firstValueFrom(toolViews, "artifactRefs"),
                        eventData.get("artifactRefs"));
                String errorText = firstText(
                        item.getErrorMsg(), firstValueFrom(toolViews, "errorMsg", "error"));
                Object argsRaw = firstValueFrom(toolViews, "argumentsRaw", "argumentsText");
                boolean argsStreaming = Boolean.TRUE.equals(
                        firstValueFrom(toolViews, "argsStreaming"));
                boolean running = "RUNNING".equalsIgnoreCase(item.getStatus());
                boolean failed = "FAILED".equalsIgnoreCase(item.getStatus())
                        || StringUtils.isNotBlank(errorText);
                Map<String, Object> stagePayload = deepSearchStage != null
                        ? deepSearchStage
                        : StreamPayloadResolver.stage(eventData);
                ToolDisplayProjector.Projection projection = ToolDisplayProjector.project(
                        toolName,
                        inputValue,
                        outputValue,
                        artifactsValue,
                        stagePayload,
                        running,
                        failed
                );

                payload.put("status", resolveToolCallStatus(
                        item.getStatus(), argsStreaming, failed));
                putIfPresent(payload, "inputText", firstText(
                        argsRaw,
                        inputValue == null ? null : JSON.toJSONString(inputValue)));
                // 入参窗口截断标记与未截断计数抄进行 payload，前端计数靠它们
                // 在窗口冻结后继续增长。只认带 argumentsLength 的入参帧：
                // 工具结果里同名的 truncated 是输出截断，不能串到入参上。
                Object argumentsLength = firstValueFrom(toolViews, "argumentsLength");
                if (argumentsLength != null || argsStreaming) {
                    putIfPresent(payload, "inputTruncated",
                            firstValueFrom(toolViews, "truncated"));
                }
                putIfPresent(payload, "inputLength", argumentsLength);
                putIfPresent(payload, "inputBodyLength",
                        firstValueFrom(toolViews, "argumentsBodyLength"));
                putIfPresent(payload, "inputLineCount",
                        firstValueFrom(toolViews, "argumentsLineCount"));
                putIfPresent(payload, "input", inputValue);
                Map<String, Object> output = new LinkedHashMap<>();
                output.put("text", StringUtils.defaultString(projection.text()));
                output.put("display", projection.display());
                if (projection.truncated()) {
                    output.put("truncated", true);
                }
                payload.put("output", output);
                if (StringUtils.isNotBlank(errorText)) {
                    Map<String, Object> error = new LinkedHashMap<>();
                    error.put("message", errorText);
                    payload.put("error", error);
                }
                putIfPresent(payload, "artifacts", artifactsValue);
                copySubAgentIdentity(payload, toolViews, eventData);
            }
            case SUBAGENT -> {
                Map<String, Object> observation = parsedToolObservation(toolViews);
                List<Map<String, Object>> views = observation == null
                        ? toolViews
                        : prependView(observation, toolViews);
                copySubAgentIdentity(payload, views, eventData);
                putIfPresent(payload, "input",
                        firstValueFrom(views, "toolParam", "input", "arguments"));
                putIfPresent(payload, "agentId", firstText(
                        firstValueFrom(views, "agentId", "subAgentId", "delegationId"),
                        eventData.get("agentId")));
                putIfPresent(payload, "agentName", firstText(
                        firstValueFrom(views, "subAgentType", "agentType", "subAgentId", "toolName")));
                putIfPresent(payload, "description",
                        firstValueFrom(views, "subAgentDescription", "description"));
                putIfPresent(payload, "summary", firstText(
                        firstValueFrom(views, "subAgentSummary", "summary", "result"),
                        contentText(firstValueFrom(views, "content"))));
                putIfPresent(payload, "state",
                        firstValueFrom(views, "subagentState", "status"));
                putIfPresent(payload, "subAgentPhase", resolveSubAgentPhase(views));
                putIfPresent(payload, "subAgentElapsedMs",
                        firstValueFrom(views, "subAgentElapsedMs", "elapsedMs", "durationMs",
                                "totalDurationMs"));
                putIfPresent(payload, "subAgentLiveText",
                        firstValueFrom(views, "subAgentLiveText", "text"));
                putIfPresent(payload, "subAgentProgressLines",
                        firstValueFrom(views, "subAgentProgressLines"));
                putIfPresent(payload, "toolCallId", firstText(
                        firstValueFrom(views, "toolCallId"),
                        firstValueFrom(views, "parentToolUseId")));
                putIfPresent(payload, "backgroundTaskId", firstText(
                        firstValueFrom(views, "backgroundTaskId"),
                        eventData.get("backgroundTaskId")));
                putIfPresent(payload, "totalTokens",
                        firstValueFrom(views, "totalTokens"));
                putIfPresent(payload, "errorMsg", firstText(
                        firstValueFrom(views, "errorMsg", "error"),
                        item.getErrorMsg()));
            }
            case ARTIFACT -> {
                Map<String, Object> fileInfo = firstFileInfoEntry(resolved);
                Map<String, Object> artifactRef = firstArtifactRef(resolved);
                putIfPresent(payload, "path", firstText(
                        fileInfo.get("relativePath"),
                        artifactRef.get("relativePath"),
                        resolved.text("relativePath", "fileName", "filePath")));
                putIfPresent(payload, "title", firstText(
                        fileInfo.get("fileName"),
                        artifactRef.get("fileName"),
                        resolved.text("fileName")));
                putIfPresent(payload, "mime", firstText(
                        fileInfo.get("mimeType"),
                        artifactRef.get("mimeType"),
                        resolved.text("mimeType")));
                putIfPresent(payload, "previewUrl", firstText(
                        fileInfo.get("domainUrl"),
                        fileInfo.get("previewUrl"),
                        artifactRef.get("domainUrl"),
                        artifactRef.get("previewUrl"),
                        resolved.text("previewUrl")));
                putIfPresent(payload, "downloadUrl", firstText(
                        fileInfo.get("ossUrl"),
                        fileInfo.get("downloadUrl"),
                        artifactRef.get("ossUrl"),
                        artifactRef.get("downloadUrl"),
                        resolved.text("downloadUrl")));
                putIfPresent(payload, "size", firstNonNull(
                        fileInfo.get("fileSize"),
                        artifactRef.get("fileSize"),
                        resolved.value("fileSize")));
                putIfPresent(payload, "resourceKey", firstText(
                        fileInfo.get("resourceKey"),
                        artifactRef.get("resourceKey"),
                        resolved.text("resourceKey")));
                putIfPresent(payload, "toolName", resolved.text("toolName"));
                putIfPresent(payload, "toolCallId", resolved.text("toolCallId"));
                putIfPresent(payload, "fileListOnly", resolved.value("fileListOnly"));
            }
            case HITL -> {
                putIfPresent(payload, "interactionType", resolved.logicalType());
                // 实时 SSE 比历史回放多一层 resultMap 信封（handler → projector → card），
                // 卡片字段可能在任意一层的 resultMap 里；按层向下找，不能只读前两层。
                putIfPresent(payload, "prompt", firstText(
                        resolved.text("prompt", "question")));
                putIfPresent(payload, "options", resolved.value("options"));
                putIfPresent(payload, "questionId", resolved.text("questionId"));
                // HITL 行必须自包含：卡片要的字段不能再去 chat.tasks / 原始事件里找。
                putIfPresent(payload, "questions", resolved.value("questions"));
                putIfPresent(payload, "answers", resolved.value("answers"));
                putIfPresent(payload, "controlId", resolved.text("controlId"));
                putIfPresent(payload, "reason", resolved.text("reason"));
                putIfPresent(payload, "streamUrl", resolved.text("streamUrl"));
                putIfPresent(payload, "sessionId", resolved.text("sessionId"));
                putIfPresent(payload, "approvalId", resolved.text("approvalId"));
                putIfPresent(payload, "toolCallId", resolved.text("toolCallId"));
                putIfPresent(payload, "planContent", resolved.value("planContent"));
                putIfPresent(payload, "editedPlanContent",
                        resolved.value("editedPlanContent"));
                putIfPresent(payload, "planFilePath", firstText(
                        resolved.text("planFilePath", "planPath", "filePath", "path")));
                putIfPresent(payload, "approved", resolved.value("approved"));
                putIfPresent(payload, "feedback", resolved.text("feedback"));
                putIfPresent(payload, "hitlStatus", resolved.text("status"));
                payload.put("resolved", item.getStatus() != null
                        && !"WAITING_INPUT".equals(item.getStatus()));
            }
            case PLAN -> {
                putIfPresent(payload, "title", resolved.text("title", "planTitle"));
                // stages/stepStatus 是计划卡进度事实：丢掉它们前端只能伪造
                // 全 in_progress，进度恒为 0/N。
                putIfPresent(payload, "stages", resolved.value("stages"));
                putIfPresent(payload, "steps", resolved.value("steps", "items"));
                putIfPresent(payload, "stepStatus", resolved.value("stepStatus"));
                putIfPresent(payload, "text", firstText(
                        item.getDelta(), resolved.text("result")));
            }
            case SYSTEM_NOTICE -> {
                String cardType = resolved.logicalType();
                if ("session_tasks".equals(cardType)) {
                    payload.put("messageType", cardType);
                    payload.put("stage", StreamPayloadResolver.stage(eventData));
                }
                payload.put("level", "info");
                payload.put("message", StringUtils.defaultString(firstText(
                        resolved.text("message", "result"), item.getErrorMsg())));
                putIfPresent(payload, "code", resolved.text("code"));
            }
            default -> {
                // turnHeader / userInput 由会话级组装生成，不会走到 run 映射。
            }
        }
        return payload;
    }

    /**
     * 从工具入参生成 deep_search 的最小阶段事实。
     *
     * <p>目录行只保留 tool_call/tool_result，不保存逐帧搜索阶段；但卡片需要的
     * 只有查询方向和阶段类型。查询在入参里，阶段由行状态决定，因此无需复制
     * 整份研究报告。</p>
     */
    private static Map<String, Object> deepSearchStage(TimelineItemView item,
                                                        List<Map<String, Object>> toolViews) {
        String query = deepSearchQuery(firstValueFrom(
                toolViews, "toolParam", "input", "arguments"));
        if (StringUtils.isBlank(query)) {
            return null;
        }
        boolean running = "RUNNING".equalsIgnoreCase(item.getStatus());
        Map<String, Object> stage = new LinkedHashMap<>();
        stage.put("messageType", running ? "extend" : "report");
        stage.put("toolName", "deep_search");
        putIfPresent(stage, "toolCallId", firstText(firstValueFrom(toolViews, "toolCallId")));
        stage.put("searchResult", Map.of("query", List.of(query)));
        return stage;
    }

    private static String deepSearchQuery(Object rawInput) {
        if (rawInput instanceof Map<?, ?> input) {
            return firstText(input.get("query"));
        }
        if (rawInput instanceof CharSequence text) {
            String value = text.toString();
            int key = value.indexOf("\"query\"");
            if (key < 0) {
                return "";
            }
            int colon = value.indexOf(':', key);
            int start = colon < 0 ? -1 : value.indexOf('"', colon + 1);
            int end = start < 0 ? -1 : value.indexOf('"', start + 1);
            return start >= 0 && end > start ? value.substring(start + 1, end) : "";
        }
        return "";
    }

    private static void copySubAgentIdentity(Map<String, Object> payload,
                                             List<Map<String, Object>> toolViews,
                                             Map<String, Object> eventData) {
        putIfPresent(payload, "childSessionId", firstText(
                firstValueFrom(toolViews, "childSessionId"),
                eventData.get("childSessionId")));
        putIfPresent(payload, "childRequestId", firstText(
                firstValueFrom(toolViews, "childRequestId"),
                eventData.get("childRequestId")));
    }

    private static String resolveSubAgentPhase(List<Map<String, Object>> toolViews) {
        String explicit = firstText(
                firstValueFrom(toolViews, "subAgentPhase", "subagentState", "phase"));
        if (StringUtils.isNotBlank(explicit)) {
            return explicit;
        }
        String observed = observedSubAgentStatus(toolViews);
        if (StringUtils.isNotBlank(observed)) {
            return observed;
        }
        return firstText(firstValueFrom(toolViews, "status"));
    }

    private static Map<String, Object> parsedToolObservation(
            List<Map<String, Object>> toolViews) {
        for (Map<String, Object> view : toolViews) {
            Object raw = view == null ? null : view.get("toolResult");
            if (!(raw instanceof String text)) {
                continue;
            }
            String trimmed = text.trim();
            if (!trimmed.startsWith("{")) {
                continue;
            }
            try {
                Map<?, ?> parsed = JSON.parseObject(trimmed, Map.class);
                if (parsed == null || parsed.isEmpty()) {
                    continue;
                }
                Map<String, Object> copy = new LinkedHashMap<>();
                parsed.forEach((key, value) -> {
                    if (key != null) {
                        copy.put(String.valueOf(key), value);
                    }
                });
                return copy;
            } catch (RuntimeException ignored) {
                // 截断或非结构化观察文本由状态文本兜底处理。
            }
        }
        return null;
    }

    private static List<Map<String, Object>> prependView(
            Map<String, Object> first,
            List<Map<String, Object>> rest) {
        List<Map<String, Object>> views = new ArrayList<>((rest == null ? 0 : rest.size()) + 1);
        views.add(first);
        if (rest != null) {
            views.addAll(rest);
        }
        return views;
    }

    private static String contentText(Object content) {
        if (content instanceof String text) {
            return text;
        }
        if (!(content instanceof List<?> blocks)) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (Object block : blocks) {
            if (block instanceof String text) {
                parts.add(text);
            } else if (block instanceof Map<?, ?> map) {
                Object text = map.get("text");
                if (text != null && StringUtils.isNotBlank(String.valueOf(text))) {
                    parts.add(String.valueOf(text));
                }
            }
        }
        return parts.isEmpty() ? null : String.join("\n", parts);
    }

    /**
     * tool_result 信封上的 status=success 是工具传输状态；子 Agent 自身的运行/终态
     * 事实在观察载荷 JSON 或 ZCode 文本里。冷回放必须优先读后者。
     */
    private static String observedSubAgentStatus(List<Map<String, Object>> toolViews) {
        for (Map<String, Object> view : toolViews) {
            Object raw = view == null ? null : view.get("toolResult");
            if (!(raw instanceof String text) || StringUtils.isBlank(text)) {
                continue;
            }
            String trimmed = text.trim();
            if (trimmed.startsWith("{")) {
                try {
                    Map<?, ?> parsed = JSON.parseObject(trimmed, Map.class);
                    if (parsed != null) {
                        Object status = parsed.get("status");
                        if (status != null && StringUtils.isNotBlank(String.valueOf(status))) {
                            return String.valueOf(status);
                        }
                        if (Boolean.TRUE.equals(parsed.get("isAsync"))) {
                            return "async_launched";
                        }
                    }
                } catch (RuntimeException ignored) {
                    // 非 JSON 观察文本继续走下面的文本兜底。
                }
            }
            if (trimmed.startsWith("Async agent launched successfully.")) {
                return "async_launched";
            }
        }
        return null;
    }

    private static boolean isNonTerminalSubAgentPhase(Object rawPhase) {
        String phase = StringUtils.lowerCase(StringUtils.trimToEmpty(
                rawPhase == null ? null : String.valueOf(rawPhase)));
        return "async_launched".equals(phase)
                || "running".equals(phase)
                || "in_progress".equals(phase)
                || "working".equals(phase)
                || "streaming".equals(phase)
                || "preparing".equals(phase);
    }

    /**
     * 工具视图可能在 {@code eventData.toolResult}、{@code resultMap.toolResult}
     * 或再嵌一层 resultMap；按“越具体越先读”收集候选，字段不再依赖单一信封。
     */
    private static List<Map<String, Object>> toolViews(Map<String, Object> eventData) {
        return toolViews(StreamPayloadResolver.resolve(eventData));
    }

    private static List<Map<String, Object>> toolViews(StreamPayloadResolver.Resolved resolved) {
        List<Map<String, Object>> layers = resolved.layers();
        List<Map<String, Object>> views = new ArrayList<>(layers.size());
        // 内层更具体：先读真正的工具载荷，再读外层包装。
        for (int index = layers.size() - 1; index >= 0; index--) {
            views.add(layers.get(index));
        }
        return views;
    }

    private static Object firstValueFrom(List<Map<String, Object>> views, String... keys) {
        for (Map<String, Object> view : views) {
            for (String key : keys) {
                Object value = view.get(key);
                if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
                    return value;
                }
            }
        }
        return null;
    }

    private static Object withDisplayMetadata(Object input,
                                              List<Map<String, Object>> views) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        for (Map<String, Object> view : views) {
            collectDisplayMetadata(view, metadata);
            // 实时帧的元数据挂在事件自己的 input 里，内层工具结果只回显原始参数。
            for (String container : List.of("input", "toolParam", "arguments")) {
                if (view.get(container) instanceof Map<?, ?> nested) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    nested.forEach((key, value) -> copy.put(String.valueOf(key), value));
                    collectDisplayMetadata(copy, metadata);
                }
            }
        }
        if (metadata.isEmpty()) {
            return input;
        }
        if (!(input instanceof Map<?, ?> map)) {
            return input;
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        map.forEach((key, value) -> merged.put(String.valueOf(key), value));
        metadata.forEach(merged::putIfAbsent);
        return merged;
    }

    private static void collectDisplayMetadata(Map<String, Object> source,
                                               Map<String, Object> target) {
        for (String key : DISPLAY_METADATA_KEYS) {
            Object value = source.get(key);
            if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
                target.putIfAbsent(key, value);
            }
        }
    }

    /**
     * 派发卡身份是账本事实：工具行一旦带 {@code childSessionId}，它就不再是普通工具，
     * 而是子 Agent 摘要行。历史回放没有 {@code subagent_start} 帧时也能靠这条还原。
     */
    private static ConversationRowKind promoteDispatchToSubagent(ConversationRowKind kind,
                                                                 TimelineItemView item,
                                                                 Map<String, Object> eventData) {
        if (kind != ConversationRowKind.TOOL_CALL) {
            return kind;
        }
        List<Map<String, Object>> views = toolViews(eventData);
        String childSessionId = firstText(firstValueFrom(views, "childSessionId"));
        if (StringUtils.isBlank(childSessionId)) {
            return kind;
        }
        String toolName = firstText(firstValueFrom(views, "toolName"));
        String subAgentType = firstText(firstValueFrom(views, "subAgentType"));
        String description = firstText(firstValueFrom(views, "subAgentDescription"));
        boolean dispatch = "agent".equals(ToolNameAliases.canonicalize(toolName))
                || StringUtils.isNotBlank(subAgentType)
                || StringUtils.isNotBlank(description)
                || StringUtils.startsWith(StringUtils.defaultString(item.getItemId()), "subagent:");
        return dispatch ? ConversationRowKind.SUBAGENT : kind;
    }

    private static Map<String, Object> eventData(TimelineItemView item) {
        Map<String, Object> payload = item.getPayload();
        if (payload == null || payload.isEmpty()) {
            return new LinkedHashMap<>();
        }
        Object raw = payload.get("eventData");
        // 目录行只有 itemId/kind/phase/status 时没有 eventData；把 payload 本身
        // 当作规范化事件读取，让缺类型显式落到 unknown，而不是 null。
        return raw instanceof Map<?, ?> map ? copyMap(map) : copyMap(payload);
    }

    /**
     * 产物行优先读 artifactRefs 里的相对路径；没有引用时回落到文件名。
     */
    private static Map<String, Object> firstArtifactRef(StreamPayloadResolver.Resolved resolved) {
        return firstMapEntry(resolved.value("artifactRefs"));
    }

    /**
     * fileInfo 可能是已序列化的 Map，也可能是实时链路里的 File / FileInfo 值对象。
     * 产物行必须从这三种形态里拿到同一组 URL 字段。
     */
    private static Map<String, Object> firstFileInfoEntry(StreamPayloadResolver.Resolved resolved) {
        Object raw = resolved.value("fileInfo");
        if (!(raw instanceof List<?> list)) {
            return new LinkedHashMap<>();
        }
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                return copyMap(map);
            }
            if (item instanceof File file) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("fileName", file.getFileName());
                entry.put("relativePath", file.getRelativePath());
                entry.put("domainUrl", file.getDomainUrl());
                entry.put("ossUrl", file.getOssUrl());
                entry.put("fileSize", file.getFileSize());
                return entry;
            }
            if (item instanceof CodeInterpreterResponse.FileInfo fileInfo) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("fileName", fileInfo.getFileName());
                entry.put("relativePath", fileInfo.getRelativePath());
                entry.put("domainUrl", fileInfo.getDomainUrl());
                entry.put("ossUrl", fileInfo.getOssUrl());
                entry.put("fileSize", fileInfo.getFileSize());
                return entry;
            }
        }
        return new LinkedHashMap<>();
    }

    private static Map<String, Object> firstMapEntry(Object raw) {
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    return copyMap(map);
                }
            }
        }
        return new LinkedHashMap<>();
    }

    private static String logicalType(Map<String, Object> eventData) {
        // 与 TimelineItemProjection.resolveLogicalType 共用同一个解析器：
        // 外层 messageType 才是卡片类型；内层 resultMap.messageType 可能是
        // deep_search 的运行阶段（search / report），不能拿它冒充卡片类型。
        return StringUtils.defaultIfBlank(
                StreamPayloadResolver.resolve(eventData).logicalType(),
                UNKNOWN_LOGICAL_TYPE);
    }

    private static Map<String, Object> copyMap(Map<?, ?> raw) {
        Map<String, Object> copy = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (key != null) {
                copy.put(String.valueOf(key), value);
            }
        });
        return copy;
    }

    private static String iso(LocalDateTime time) {
        return ConversationRowWireTime.iso(time);
    }

    private static String firstText(Object... values) {
        for (Object value : values) {
            if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
                return String.valueOf(value);
            }
        }
        return null;
    }

    /**
     * 与 {@link #firstText} 相同，但保留原始首尾空白：正文和增量不能 trim。
     */
    private static String firstRawText(Object... values) {
        for (Object value : values) {
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value);
            if (StringUtils.isNotBlank(text)) {
                return text;
            }
        }
        return null;
    }

    private static Object firstNonNull(Object... values) {
        for (Object value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }
}
