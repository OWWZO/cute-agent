package org.wwz.ai.application.agent.conversation;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowKind;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;
import org.wwz.ai.domain.agent.runtime.llm.ContextUsageBreakdownItem;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 会话级完整状态。
 *
 * <p>它是 canonical 行集合的服务端归约结果，不是第二套业务事实：客户端刷新时
 * 一次拿到“现在是否在跑、还欠哪些确认、有哪些子 Agent、当前计划”，不需要
 * 再扫旧任务树或按行猜。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationSessionState {

    private static final Set<String> PENDING_INTERACTION_STATUSES = Set.of(
            "pending", "waiting", "waiting_input", "running", "in_progress");

    private static final Set<String> RENDERABLE_INTERACTION_TYPES = Set.of(
            "ask_user_question", "desktop_control", "plan_approval");

    private Control control;

    private Queue queue;

    /**
     * 本次输入的准入路由。客户端只表达“想怎么发”，最终由服务端裁决；
     * 前端不得再用运行态自己猜 inject / new run。
     */
    private InputRouting inputRouting;

    private List<PendingInteraction> pendingInteractions;

    private Subagents subagents;

    private List<BackgroundWork> backgroundWorks;

    private Plan plan;

    /**
     * 当前轮次的上下文占用。它不是一行：{@code context_usage} 是会话级状态，
     * 刷新后必须和实时流看到同一个值。
     */
    private ContextUsage contextUsage;

    /**
     * 从行集合归约。控制态优先认最新轮次头，其次才是会话顶层状态；
     * 这样实时投影里轮次头收口后，state 不会停在冷快照的旧状态。
     */
    public static ConversationSessionState fromRows(
            List<ConversationRow> rows,
            ConversationRowStatus fallbackStatus) {
        return fromRows(rows, fallbackStatus, List.of());
    }

    /**
     * 从行集合归约，并带上 Inbox 队列投影。
     *
     * <p>队列是会话级状态，不参与行排序；它和行来自同一次快照，刷新后
     * 不会出现“行已投递、队列还在排队”的漂移。</p>
     */
    public static ConversationSessionState fromRows(
            List<ConversationRow> rows,
            ConversationRowStatus fallbackStatus,
            List<QueueItem> queueItems) {
        return fromRows(rows, fallbackStatus, queueItems, null);
    }

    public static ConversationSessionState fromRows(
            List<ConversationRow> rows,
            ConversationRowStatus fallbackStatus,
            List<QueueItem> queueItems,
            ContextUsage contextUsage) {
        return fromRows(rows, fallbackStatus, queueItems, contextUsage, null, null);
    }

    /**
     * 从行集合归约，并保留会话级权威名册与后台任务状态。
     *
     * <p>名册与后台任务不参与行归约；时间线只负责当前窗口画什么，
     * 不允许懒加载或 summary 裁剪反向影响“有哪些子 Agent”。</p>
     */
    public static ConversationSessionState fromRows(
            List<ConversationRow> rows,
            ConversationRowStatus fallbackStatus,
            List<QueueItem> queueItems,
            ContextUsage contextUsage,
            Subagents authoritativeSubagents,
            List<BackgroundWork> backgroundWorks) {
        List<ConversationRow> safeRows = rows == null ? List.of() : rows;
        ConversationRow latestHeader = null;
        ConversationRow latestFailed = null;
        ConversationRow latestPlan = null;
        Map<String, PendingInteraction> pendingByIdentity = new LinkedHashMap<>();

        for (ConversationRow row : safeRows) {
            if (row == null) {
                continue;
            }
            if (row.getStatus() == ConversationRowStatus.FAILED
                    && (latestFailed == null
                    || row.getOrderKey() >= latestFailed.getOrderKey())) {
                latestFailed = row;
            }
            if (row.getKind() == null) {
                continue;
            }
            switch (row.getKind()) {
                case TURN_HEADER -> {
                    if (latestHeader == null
                            || row.getOrderKey() >= latestHeader.getOrderKey()) {
                        latestHeader = row;
                    }
                }
                case HITL -> {
                    String identity = hitlIdentity(row);
                    pendingByIdentity.remove(identity);
                    PendingInteraction interaction = pendingInteraction(row);
                    if (interaction != null) {
                        pendingByIdentity.put(identity, interaction);
                    }
                }
                case SUBAGENT -> {
                    // 子 Agent 名册是会话级权威投影，不再从当前可见行推导。
                }
                case PLAN -> {
                    if (latestPlan == null
                            || row.getOrderKey() >= latestPlan.getOrderKey()) {
                        latestPlan = row;
                    }
                }
                default -> {
                }
            }
        }

        ConversationRowStatus controlStatus = latestHeader != null
                && latestHeader.getStatus() != null
                ? latestHeader.getStatus()
                : fallbackStatus;
        if (controlStatus == null) {
            controlStatus = ConversationRowStatus.RUNNING;
        }

        boolean autoDrain = queueItems == null
                || queueItems.stream().noneMatch(item -> item != null
                && "HELD".equalsIgnoreCase(item.getState()));
        List<QueueItem> safeQueue = queueItems == null ? List.of() : List.copyOf(queueItems);
        Subagents nextSubagents = authoritativeSubagents == null
                ? Subagents.empty()
                : authoritativeSubagents;
        return ConversationSessionState.builder()
                .control(Control.builder()
                        .phase(phase(controlStatus))
                        .canStop(controlStatus == ConversationRowStatus.RUNNING
                                || controlStatus == ConversationRowStatus.WAITING_INPUT)
                        .stopState(stopState(controlStatus))
                        .lastError(controlStatus == ConversationRowStatus.FAILED
                                ? errorText(latestFailed)
                                : null)
                        .build())
                .queue(Queue.builder()
                        .items(safeQueue)
                        .autoDrain(autoDrain)
                        .pauseReason(null)
                        .build())
                .inputRouting(inputRouting(controlStatus, safeQueue, autoDrain))
                .pendingInteractions(List.copyOf(pendingByIdentity.values()))
                .subagents(nextSubagents)
                .backgroundWorks(backgroundWorks == null
                        ? List.of()
                        : List.copyOf(backgroundWorks))
                .plan(plan(latestPlan))
                .contextUsage(contextUsage)
                .build();
    }

    /**
     * 输入路由是服务端投影，不是前端预判：
     * 运行中一律 guide；停止后仍有 HELD 时交给用户显式选择；
     * 其余情况按队列是否自动排水区分 enqueue / startNow。
     */
    private static InputRouting inputRouting(ConversationRowStatus status,
                                             List<QueueItem> queueItems,
                                             boolean autoDrain) {
        int queueSize = queueItems == null ? 0 : queueItems.size();
        if (status == ConversationRowStatus.RUNNING
                || status == ConversationRowStatus.WAITING_INPUT) {
            return InputRouting.builder()
                    .mode("guide")
                    .queueSize(queueSize)
                    .build();
        }
        if (queueSize > 0 && !autoDrain) {
            return InputRouting.builder()
                    .mode("choice")
                    .reasonCode("held_queue")
                    .queueSize(queueSize)
                    .build();
        }
        if (queueSize > 0) {
            return InputRouting.builder()
                    .mode("enqueue")
                    .queueSize(queueSize)
                    .build();
        }
        return InputRouting.builder()
                .mode("startNow")
                .queueSize(0)
                .build();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class InputRouting {
        /** startNow / enqueue / guide / reject / choice */
        private String mode;
        private String reasonCode;
        private Integer queueSize;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ContextUsage {
        private Integer max;
        private Integer used;
        private Integer promptTokens;
        private Integer completionTokens;
        private Integer sys;
        private Integer tools;
        private Integer history;
        private String source;
        private java.util.List<ContextUsageBreakdownItem> breakdown;
        private String method;
        private String confidence;
        private String tokenizer;

        /**
         * 从 {@code context_usage} 帧的摊平载荷读取；没有有效占用时返回 null。
         */
        public static ContextUsage fromPayload(Map<String, Object> payload) {
            if (payload == null || payload.isEmpty()) {
                return null;
            }
            Integer promptTokens = intValue(payload.get("promptTokens"));
            Integer completionTokens = intValue(payload.get("completionTokens"));
            Integer usedRaw = intValue(payload.get("used"));
            Integer sys = intValue(payload.get("sys"));
            Integer tools = intValue(payload.get("tools"));
            Integer history = intValue(payload.get("history"));
            int segment = zero(sys) + zero(tools) + zero(history);
            int measured = zero(promptTokens) + zero(completionTokens);
            int used = Math.max(Math.max(zero(usedRaw), measured), segment);
            if (used <= 0) {
                return null;
            }
            Integer max = intValue(payload.get("max"));
            String source = payload.get("source") == null
                    ? null : String.valueOf(payload.get("source"));
            return ContextUsage.builder()
                    .max(max != null && max > 0 ? max : null)
                    .used(used)
                    .promptTokens(promptTokens)
                    .completionTokens(completionTokens)
                    .sys(sys)
                    .tools(tools)
                    .history(history)
                    .breakdown(breakdownItems(payload.get("breakdown")))
                    .method(stringValue(payload.get("method")))
                    .confidence(stringValue(payload.get("confidence")))
                    .tokenizer(stringValue(payload.get("tokenizer")))
                    .source(StringUtils.isNotBlank(source)
                            ? source
                            : (promptTokens != null && promptTokens > 0
                                    ? "measured" : "estimate"))
                    .build();
        }

        private static int zero(Integer value) {
            return value == null ? 0 : Math.max(0, value);
        }

        private static Integer intValue(Object value) {
            if (value instanceof Number number) {
                return number.intValue();
            }
            if (value == null) {
                return null;
            }
            try {
                return Integer.parseInt(String.valueOf(value).trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        private static String stringValue(Object value) {
            return value == null ? null : String.valueOf(value);
        }

        private static java.util.List<ContextUsageBreakdownItem> breakdownItems(Object value) {
            if (!(value instanceof java.util.List<?> list) || list.isEmpty()) {
                return java.util.List.of();
            }
            java.util.List<ContextUsageBreakdownItem> items = new java.util.ArrayList<>();
            for (Object raw : list) {
                if (!(raw instanceof java.util.Map<?, ?> map)) {
                    continue;
                }
                items.add(ContextUsageBreakdownItem.builder()
                        .source(stringValue(map.get("source")))
                        .chars(intValueOrZero(map.get("chars")))
                        .tokens(intValueOrZero(map.get("tokens")))
                        .tokenMethod(stringValue(map.get("tokenMethod")))
                        .confidence(stringValue(map.get("confidence")))
                        .tokenizer(stringValue(map.get("tokenizer")))
                        .build());
            }
            return java.util.List.copyOf(items);
        }

        private static int intValueOrZero(Object value) {
            Integer parsed = intValue(value);
            return parsed == null ? 0 : Math.max(0, parsed);
        }
    }

    private static PendingInteraction pendingInteraction(ConversationRow row) {
        String interactionType = payloadText(row, "interactionType");
        if (!RENDERABLE_INTERACTION_TYPES.contains(interactionType)
                || !isPending(row)) {
            return null;
        }
        return PendingInteraction.builder()
                .rowId(row.getRowId())
                .interactionType(interactionType)
                .runId(StringUtils.defaultString(row.getRunId()))
                .turnId(StringUtils.defaultString(row.getTurnId()))
                .createdAt(StringUtils.defaultString(row.getCreatedAt()))
                .build();
    }

    private static boolean isPending(ConversationRow row) {
        if (Boolean.TRUE.equals(payload(row, "resolved"))
                || row.getStatus() == ConversationRowStatus.FAILED
                || row.getStatus() == ConversationRowStatus.CANCELLED) {
            return false;
        }
        String hitlStatus = StringUtils.lowerCase(payloadText(row, "hitlStatus"));
        if (StringUtils.isNotBlank(hitlStatus)) {
            return PENDING_INTERACTION_STATUSES.contains(hitlStatus);
        }
        return row.getStatus() == ConversationRowStatus.WAITING_INPUT
                || row.getStatus() == ConversationRowStatus.RUNNING;
    }

    private static Plan plan(ConversationRow row) {
        if (row == null) {
            return null;
        }
        Object stepsValue = payload(row, "steps");
        List<Object> steps = stepsValue instanceof List<?> list
                ? new ArrayList<>(list)
                : List.of();
        return Plan.builder()
                .title(payloadText(row, "title"))
                .steps(steps)
                .status(row.getStatus() == null ? null : row.getStatus().wireValue())
                .updatedAt(StringUtils.defaultString(row.getUpdatedAt()))
                .build();
    }

    private static String hitlIdentity(ConversationRow row) {
        String explicit = firstNonBlank(
                payloadText(row, "questionId"),
                payloadText(row, "approvalId"),
                payloadText(row, "controlId"),
                payloadText(row, "toolCallId"));
        return StringUtils.defaultString(payloadText(row, "interactionType"))
                + ":" + StringUtils.defaultIfBlank(explicit, row.getRowId());
    }

    private static String errorText(ConversationRow row) {
        if (row == null) {
            return null;
        }
        return firstNonBlank(
                payloadText(row, "error"),
                payloadText(row, "message"),
                payloadText(row, "text"));
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (StringUtils.isNotBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private static String phase(ConversationRowStatus status) {
        return switch (status) {
            case RUNNING -> "running";
            case WAITING_INPUT -> "waitingInput";
            case COMPLETED -> "completed";
            case FAILED -> "failed";
            case CANCELLED -> "cancelled";
        };
    }

    private static String stopState(ConversationRowStatus status) {
        if (status == ConversationRowStatus.RUNNING
                || status == ConversationRowStatus.WAITING_INPUT) {
            return "stoppable";
        }
        return status == ConversationRowStatus.CANCELLED ? "stopped" : "idle";
    }

    private static Object payload(ConversationRow row, String key) {
        return row == null || row.getPayload() == null
                ? null
                : row.getPayload().get(key);
    }

    private static String payloadText(ConversationRow row, String key) {
        Object value = payload(row, key);
        return value == null ? null : String.valueOf(value);
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Control {
        private String phase;
        private boolean canStop;
        private String stopState;
        private String lastError;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Queue {
        private List<QueueItem> items;
        private boolean autoDrain;
        private String pauseReason;
    }

    /**
     * 队列展示项。身份只认 {@code itemId / clientMessageId}，
     * {@code preview} 只用于展示，不能反推消息。
     */
    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class QueueItem {
        private String itemId;
        private String clientMessageId;
        private String state;
        private String preview;
        private String createdAt;
        private boolean canCancel;
        private boolean canResume;
        private boolean canRetry;
        private Integer attemptCount;
        private String lastErrorCode;
        private String lastErrorMsg;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PendingInteraction {
        private String rowId;
        private String interactionType;
        private String runId;
        private String turnId;
        private String createdAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Subagents {
        private int revision;
        private List<String> childSessionIds;
        private List<RunningSubagent> running;
        private int endedTotal;
        private boolean degraded;

        public static Subagents empty() {
            return Subagents.builder()
                    .revision(0)
                    .childSessionIds(List.of())
                    .running(List.of())
                    .endedTotal(0)
                    .degraded(false)
                    .build();
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RunningSubagent {
        private String childSessionId;
        private String agentId;
        private String toolCallId;
        private String subagentType;
        private String title;
        private String summary;
        /** running / waiting / blocked */
        private String status;
        private String startedAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BackgroundWork {
        private String workId;
        /** subagent / bash / generic */
        private String kind;
        private String title;
        /** running / resultPending / failed / cancelled */
        private String status;
        private String startedAt;
        private String endedAt;
        private Boolean cancellable;
        private Boolean blocked;
        private String anchorRowId;
        private String childSessionId;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Plan {
        private String title;
        private List<Object> steps;
        private String status;
        private String updatedAt;
    }
}
