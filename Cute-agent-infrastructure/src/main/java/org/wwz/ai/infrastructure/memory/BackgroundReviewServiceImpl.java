package org.wwz.ai.infrastructure.memory;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.memory.ltm.BackgroundReviewService;
import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.domain.agent.memory.ltm.LtmAgentForkSupport;
import org.wwz.ai.domain.agent.memory.ltm.LtmForkExecutionEvent;
import org.wwz.ai.domain.agent.memory.ltm.LtmForkParity;
import org.wwz.ai.domain.agent.memory.ltm.LtmForkRunResult;
import org.wwz.ai.domain.agent.memory.ltm.LtmOwner;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hermes 对齐后台 review：父 system/tools 原样 + 全量 messages + runtime memory 白名单。
 */
@Slf4j
@Service
public class BackgroundReviewServiceImpl implements BackgroundReviewService {

    private static final int BACKGROUND_REVIEW_THREADS = 4;
    private static final int BACKGROUND_REVIEW_QUEUE_SIZE = 64;
    // 保留原有并发/排队/拒绝语义，只把工作线程切换为虚拟线程。
    private static final ExecutorService REVIEW_EXECUTOR = new ThreadPoolExecutor(
            BACKGROUND_REVIEW_THREADS,
            BACKGROUND_REVIEW_THREADS,
            0L,
            java.util.concurrent.TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(BACKGROUND_REVIEW_QUEUE_SIZE),
            Thread.ofVirtual().name("ltm-bg-review-", 1).factory(),
            new ThreadPoolExecutor.AbortPolicy());

    private final ObjectProvider<CuteRuntimeDependencies> runtimeDependenciesProvider;
    private final ObjectProvider<MemoryIndexPort> memoryIndexPortProvider;

    private final Map<String, AtomicInteger> turnCounters = new ConcurrentHashMap<>();
    private final Map<String, Boolean> inFlight = new ConcurrentHashMap<>();

    private volatile boolean enabled = false;
    private volatile int nudgeInterval = 10;
    private volatile int maxSteps = 6;
    private volatile long timeoutSeconds = 90L;

    public BackgroundReviewServiceImpl(ObjectProvider<CuteRuntimeDependencies> runtimeDependenciesProvider,
                                       ObjectProvider<MemoryIndexPort> memoryIndexPortProvider) {
        this.runtimeDependenciesProvider = runtimeDependenciesProvider;
        this.memoryIndexPortProvider = memoryIndexPortProvider;
    }

    public void configure(boolean enabled, int nudgeInterval, long timeoutSeconds, int maxSteps) {
        this.enabled = enabled;
        this.nudgeInterval = Math.max(1, nudgeInterval);
        this.timeoutSeconds = timeoutSeconds > 0 ? timeoutSeconds : 90L;
        this.maxSteps = Math.max(1, maxSteps);
        log.info("background-review configured enabled={} nudgeInterval={} timeoutSec={} maxSteps={}",
                this.enabled, this.nudgeInterval, this.timeoutSeconds, this.maxSteps);
    }

    /** 兼容旧 configure 签名 */
    public void configure(boolean enabled, int nudgeInterval, int materialMaxChars, long timeoutSeconds) {
        configure(enabled, nudgeInterval, timeoutSeconds, 6);
    }

    @Override
    public void maybeScheduleAfterSuccessTurn(String sessionId,
                                              String requestId,
                                              LtmOwner owner,
                                              String userQuery,
                                              String assistantSummary,
                                              List<Message> conversationSnapshot,
                                              String parentSystemPrompt,
                                              ToolCollection parentTools) {
        if (!enabled) {
            log.info("background-review skip reason=disabled sessionId={}", sessionId);
            return;
        }
        if (owner == null) {
            log.info("background-review skip reason=null-owner sessionId={}", sessionId);
            recordSkip(sessionId, requestId, null, conversationSnapshot, "null-owner");
            return;
        }
        if (StringUtils.isBlank(sessionId)) {
            log.info("background-review skip reason=blank-sessionId");
            return;
        }
        // 嵌套 fork 自身不再调度
        if (StringUtils.isNotBlank(requestId)
                && (requestId.contains("-flush") || requestId.contains("-bg-review"))) {
            return;
        }
        int count = turnCounters.computeIfAbsent(sessionId, k -> new AtomicInteger(0)).incrementAndGet();
        log.info("background-review tick sessionId={} count={}/{} requestId={} snapshotMsgs={} hasSystem={} hasTools={}",
                sessionId, count, nudgeInterval, requestId,
                conversationSnapshot == null ? 0 : conversationSnapshot.size(),
                StringUtils.isNotBlank(parentSystemPrompt),
                parentTools != null);
        if (count % nudgeInterval != 0) {
            log.info("background-review skip reason=interval sessionId={} count={} needMultipleOf={}",
                    sessionId, count, nudgeInterval);
            return;
        }
        if (inFlight.putIfAbsent(sessionId, Boolean.TRUE) != null) {
            log.info("background-review skip reason=in-flight sessionId={}", sessionId);
            recordSkip(sessionId, requestId, owner, conversationSnapshot, "in-flight");
            return;
        }

        List<Message> snapshot = conversationSnapshot == null
                ? List.of()
                : new ArrayList<>(conversationSnapshot);
        String system = parentSystemPrompt;
        ToolCollection tools = parentTools;

        try {
            REVIEW_EXECUTOR.execute(() -> {
                try {
                    runReviewFork(sessionId, requestId, owner, snapshot, system, tools);
                } catch (Exception e) {
                    log.warn("background-review fork error sessionId={}: {}", sessionId, e.toString(), e);
                    recordSkip(sessionId, requestId, owner, snapshot, "executor-error");
                } finally {
                    inFlight.remove(sessionId);
                }
            });
            log.info("background-review scheduled on bounded executor sessionId={}", sessionId);
        } catch (RejectedExecutionException e) {
            inFlight.remove(sessionId);
            log.warn("background-review rejected by bounded executor sessionId={}", sessionId);
            recordSkip(sessionId, requestId, owner, snapshot, "executor-rejected");
        }
    }

    private void runReviewFork(String sessionId,
                               String requestId,
                               LtmOwner owner,
                               List<Message> snapshot,
                               String parentSystemPrompt,
                               ToolCollection parentTools) {
        CuteRuntimeDependencies deps = runtimeDependenciesProvider.getIfAvailable();
        if (deps == null) {
            log.warn("background-review abort depsNull sessionId={}", sessionId);
            recordSkip(sessionId, requestId, owner, snapshot, "deps-null");
            return;
        }
        LtmForkParity parity = LtmForkParity.forReview(parentSystemPrompt, parentTools, snapshot);
        log.info("background-review fork start sessionId={} snapshotMsgs={} paritySystem={} parityTools={}",
                sessionId,
                snapshot == null ? 0 : snapshot.size(),
                parity.hasSystemPrompt(),
                parity.hasParentTools());
        LtmForkRunResult result = LtmAgentForkSupport.runParityFork(
                deps,
                owner,
                sessionId,
                requestId,
                parity,
                LtmAgentForkSupport.REVIEW_DIRECTIVE,
                maxSteps,
                timeoutSeconds,
                "bg-review");
        log.info("background-review fork done sessionId={} status={} appliedApprox={} durationMs={}",
                sessionId, result.getStatus(), result.appliedOrZero(), result.getDurationMs());
        recordResult(sessionId, requestId, owner, snapshot == null ? 0 : snapshot.size(), result);
    }

    private void recordSkip(String sessionId,
                            String requestId,
                            LtmOwner owner,
                            List<Message> snapshot,
                            String reason) {
        LtmForkExecutionEvent event = baseEvent(sessionId, requestId, owner)
                .forkKind(LtmForkExecutionEvent.KIND_BG_REVIEW)
                .status(LtmForkExecutionEvent.STATUS_SKIPPED)
                .skipReason(reason)
                .snapshotMessageCount(snapshot == null ? 0 : snapshot.size())
                .maxSteps(maxSteps)
                .timeoutSeconds(timeoutSeconds)
                .appliedCount(0)
                .build();
        persist(event);
    }

    private void recordResult(String sessionId,
                              String requestId,
                              LtmOwner owner,
                              int snapshotMsgs,
                              LtmForkRunResult result) {
        LtmForkExecutionEvent event = baseEvent(sessionId, requestId, owner)
                .forkKind(LtmForkExecutionEvent.KIND_BG_REVIEW)
                .forkRequestId(result.getForkRequestId())
                .status(result.getStatus())
                .skipReason(result.getSkipReason())
                .snapshotMessageCount(snapshotMsgs)
                .maxSteps(maxSteps)
                .timeoutSeconds(timeoutSeconds)
                .durationMs(result.getDurationMs())
                .entriesBefore(result.getEntriesBefore())
                .entriesAfter(result.getEntriesAfter())
                .appliedCount(result.appliedOrZero())
                .errorMessage(StringUtils.left(result.getErrorMessage(), 1000))
                .detailJson(StringUtils.left(result.getWrittenEntriesJson(), 500_000))
                .build();
        persist(event);
    }

    private LtmForkExecutionEvent.LtmForkExecutionEventBuilder baseEvent(String sessionId,
                                                                         String requestId,
                                                                         LtmOwner owner) {
        return LtmForkExecutionEvent.builder()
                .sessionId(StringUtils.defaultIfBlank(sessionId, "unknown"))
                .triggerRequestId(StringUtils.defaultIfBlank(requestId, "unknown"))
                .ownerType(owner == null || owner.getType() == null ? null : owner.getType().name())
                .ownerId(owner == null ? null : owner.getId())
                .deleted(0);
    }

    /** fork 执行记录改走 runtime_work_items（work_class=memory_capture）。 */
    private void persist(LtmForkExecutionEvent event) {
        try {
            MemoryIndexPort port = memoryIndexPortProvider.getIfAvailable();
            if (port == null || event == null) {
                return;
            }
            String state = switch (event.getStatus() == null ? 0 : event.getStatus()) {
                case LtmForkExecutionEvent.STATUS_SUCCESS -> "completed";
                case LtmForkExecutionEvent.STATUS_SKIPPED -> "cancelled";
                default -> "failed";
            };
            java.util.Map<String, Object> detail = new java.util.LinkedHashMap<>();
            detail.put("fork_kind", event.getForkKind());
            detail.put("fork_request_id", event.getForkRequestId());
            detail.put("skip_reason", event.getSkipReason());
            detail.put("owner_type", event.getOwnerType());
            detail.put("user_turns", event.getUserTurns());
            detail.put("snapshot_message_count", event.getSnapshotMessageCount());
            detail.put("max_steps", event.getMaxSteps());
            detail.put("timeout_seconds", event.getTimeoutSeconds());
            detail.put("duration_ms", event.getDurationMs());
            detail.put("entries_before", event.getEntriesBefore());
            detail.put("entries_after", event.getEntriesAfter());
            detail.put("applied_count", event.getAppliedCount());
            detail.put("error_message", event.getErrorMessage());
            detail.put("written_entries", event.getDetailJson());
            port.recordForkWork(event.getOwnerId(), event.getSessionId(),
                    event.getTriggerRequestId(), event.getForkKind(), state,
                    com.alibaba.fastjson.JSON.toJSONString(detail), event.getDurationMs());
        } catch (Exception e) {
            log.warn("record ltm fork work item failed sessionId={}: {}",
                    event == null ? null : event.getSessionId(), e.toString());
        }
    }

}
