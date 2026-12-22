package org.wwz.ai.application.agent.events;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskCompletionEvent;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.runtime.events.EventIngestResult;
import org.wwz.ai.domain.agent.runtime.events.ExternalEventPort;
import org.wwz.ai.domain.agent.runtime.events.ExternalEventRecord;
import org.wwz.ai.domain.agent.runtime.events.ExternalEventSubscription;
import org.wwz.ai.domain.agent.runtime.events.InboundEvent;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionNotificationHub;
import org.wwz.ai.domain.agent.runtime.tasklist.TaskNotification;
import org.wwz.ai.domain.agent.runtime.tasklist.TasklistPersistencePort;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * 事件收件内核：验签由入口层完成，这里负责幂等、事务落库、入箱与提交后唤醒。
 */
@Slf4j
@Service
public class EventIngestApplicationService {

    private static final int MAX_INTERNAL_PAYLOAD_BYTES = 1024 * 1024;
    private static final int MAX_EXTERNAL_PAYLOAD_BYTES = 64 * 1024;

    @Autowired(required = false)
    private SessionInboxPort sessionInboxPort;

    @Autowired(required = false)
    private TasklistPersistencePort tasklistPersistencePort;

    @Autowired(required = false)
    private ExternalEventPort externalEventPort;

    @Autowired(required = false)
    private BackgroundTaskWakePort backgroundTaskWakePort;

    @Autowired(required = false)
    private IExecutionLedgerReadRepository executionLedgerReadRepository;

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    public EventIngestResult ingest(InboundEvent event, String forcedTrustLevel) {
        InboundEvent normalized = normalize(event, forcedTrustLevel);
        String invalid = validate(normalized);
        if (invalid != null) {
            return EventIngestResult.rejected(normalized == null ? null : normalized.getEventId(), invalid);
        }
        if (externalEventPort == null || sessionInboxPort == null) {
            return EventIngestResult.failed(normalized.getEventId(), "event gateway persistence is not configured");
        }

        ExternalEventRecord record = ExternalEventRecord.builder()
                .eventId(normalized.getEventId())
                .source(normalized.getSource())
                .eventType(normalized.getType())
                .idempotencyKey(normalized.getIdempotencyKey())
                .targetSessionId(normalized.getSubjectSessionId())
                .deliveryMode(normalized.getDeliveryMode())
                .trustLevel(normalized.getTrustLevel())
                .summary(truncate(normalized.getSummary(), 1000))
                .payloadJson(normalized.getPayloadJson())
                .occurredAtMs(normalized.getOccurredAtMs())
                .receivedAtMs(System.currentTimeMillis())
                .status(ExternalEventRecord.STATUS_RECEIVED)
                .build();
        return runTransactional(normalized, record, () -> {
            if (!externalEventPort.insertIfAbsent(record)) {
                Optional<TxOutcome> shortCircuit = claimExistingEvent(record);
                if (shortCircuit.isPresent()) {
                    return shortCircuit.get();
                }
            }
            return process(normalized, null);
        });
    }

    /**
     * 重放一条已记录的 FAILED / IGNORED 事件；使用递增后缀生成新的 Inbox 幂等键。
     *
     * @return null 表示事件不存在
     */
    public EventIngestResult replayExternalEvent(String eventId) {
        if (externalEventPort == null || sessionInboxPort == null) {
            return EventIngestResult.failed(eventId, "event gateway persistence is not configured");
        }
        Optional<ExternalEventRecord> found = externalEventPort.findByEventId(eventId);
        if (found.isEmpty()) {
            return null;
        }
        ExternalEventRecord record = found.get();
        if (!ExternalEventRecord.STATUS_FAILED.equals(record.getStatus())
                && !ExternalEventRecord.STATUS_IGNORED.equals(record.getStatus())
                && !ExternalEventRecord.STATUS_RECEIVED.equals(record.getStatus())) {
            return EventIngestResult.rejected(eventId,
                    "event already terminal; replay only for FAILED/IGNORED/RECEIVED");
        }
        InboundEvent event = InboundEvent.builder()
                .eventId(record.getEventId())
                .idempotencyKey(record.getIdempotencyKey())
                .source(record.getSource())
                .type(record.getEventType())
                .occurredAtMs(record.getOccurredAtMs())
                .subjectSessionId(record.getTargetSessionId())
                .summary(record.getSummary())
                .payloadJson(record.getPayloadJson())
                .trustLevel(record.getTrustLevel())
                .deliveryMode(record.getDeliveryMode())
                .build();
        return runTransactional(event, record, () -> {
              int replayCount = externalEventPort.incrementReplayCount(eventId, record.getVersion());
            if (replayCount <= 0) {
                  return new TxOutcome(EventIngestResult.duplicate(eventId), null, null);
            }
            return process(event, ":r" + replayCount);
        });
    }

    private Optional<TxOutcome> claimExistingEvent(ExternalEventRecord record) {
        Optional<ExternalEventRecord> existing = externalEventPort.findByEventId(record.getEventId());
        if (existing.isEmpty()) {
            existing = externalEventPort.findBySourceAndIdempotencyKey(
                    record.getSource(), record.getIdempotencyKey());
        }
        if (existing.isEmpty()) {
            return Optional.of(new TxOutcome(
                    EventIngestResult.duplicate(record.getEventId()), null, null));
        }
        ExternalEventRecord row = existing.get();
        String status = row.getStatus();
        if (ExternalEventRecord.STATUS_REJECTED.equals(status)) {
            return Optional.of(new TxOutcome(
                    EventIngestResult.rejected(row.getEventId(),
                            StringUtils.defaultIfBlank(row.getErrorMsg(), "event rejected")),
                    null, null));
        }
        if (ExternalEventRecord.STATUS_FAILED.equals(status)
                || ExternalEventRecord.STATUS_RECEIVED.equals(status)) {
            // 同幂等键换 eventId 重试：旧行必须收敛成 SUPERSEDED，
            // 否则它会永远停在 RECEIVED，之后每次重试都被当成「还在处理」。
            if (!StringUtils.equals(row.getEventId(), record.getEventId())) {
                externalEventPort.markSuperseded(row.getEventId(), record.getEventId());
                return Optional.empty();
            }
            // CAS 抢占：两个并发 retry 只有一个能把版本推进到 PROCESSING。
            if (externalEventPort.claimForRetry(row.getEventId(), row.getVersion())) {
                return Optional.empty();
            }
        }
        return Optional.of(new TxOutcome(
                EventIngestResult.duplicate(record.getEventId()), null, null));
    }

    private EventIngestResult runTransactional(InboundEvent event,
                                               ExternalEventRecord record,
                                               Supplier<TxOutcome> action) {
        TxOutcome outcome;
        try {
            outcome = inTransaction(action);
        } catch (IngestFailure e) {
            log.warn("event ingest failed eventId={} source={} type={} reason={}",
                    event.getEventId(), event.getSource(), event.getType(), e.getMessage());
            recordFailure(record, e.resultStatus, e.getMessage(), event.getSubjectSessionId());
            return EventIngestResult.builder()
                    .status(e.resultStatus)
                    .eventId(event.getEventId())
                    .errorMessage(e.getMessage())
                    .errorCode(e.errorCode)
                    .build();
        } catch (Exception e) {
            log.warn("event ingest error eventId={} source={} type={}",
                    event.getEventId(), event.getSource(), event.getType(), e);
            String message = StringUtils.defaultIfBlank(
                    e.getMessage(), e.getClass().getSimpleName());
            recordFailure(record, ExternalEventRecord.STATUS_FAILED,
                    message, event.getSubjectSessionId());
            return EventIngestResult.failed(event.getEventId(), message);
        }

        boolean woken = false;
        if (outcome.wakeAction() != null) {
            try {
                woken = outcome.wakeAction().getAsBoolean();
            } catch (Exception e) {
                log.warn("event wake failed eventId={} sessionId={}",
                        event.getEventId(), outcome.wakeSessionId(), e);
            }
        }
        EventIngestResult base = outcome.result();
        if (!base.deliveredToInbox() || base.isWakeScheduled() == woken) {
            return base;
        }
        return EventIngestResult.builder()
                .status(base.getStatus())
                .eventId(base.getEventId())
                .inboxItemId(base.getInboxItemId())
                .wakeScheduled(woken)
                .errorMessage(base.getErrorMessage())
                .errorCode(base.getErrorCode())
                .build();
    }

    private void recordFailure(ExternalEventRecord record,
                               String status,
                               String errorMessage,
                               String targetSessionId) {
        if (externalEventPort == null || record == null) {
            return;
        }
        String error = truncate(errorMessage, 500);
        try {
            inRequiresNew(() -> {
                ExternalEventRecord failed = record.toBuilder()
                        .status(status)
                        .targetSessionId(targetSessionId)
                        .errorMsg(error)
                        .build();
                if (!externalEventPort.insertIfAbsent(failed)) {
                    externalEventPort.markFailureIfPending(record.getEventId(), status, error);
                }
                return null;
            });
        } catch (Exception e) {
            log.warn("event failure audit failed eventId={} status={}",
                    record.getEventId(), status, e);
        }
    }

    private TxOutcome process(InboundEvent event, String replaySuffix) {
        if (InboundEvent.SOURCE_SHELL.equals(event.getSource())
                && InboundEvent.TYPE_SHELL_COMPLETED.equals(event.getType())) {
            return processShellCompletion(event);
        }
        return processExternalEvent(event, replaySuffix);
    }

    private TxOutcome processShellCompletion(InboundEvent event) {
        JSONObject payload = parsePayload(event.getPayloadJson());
        String taskId = StringUtils.defaultIfBlank(event.getSubjectTaskId(),
                payload.getString("sessionId"));
        if (StringUtils.isBlank(taskId)) {
            throw new IngestFailure(EventIngestResult.STATUS_REJECTED,
                    "shell event missing taskId", "INVALID_EVENT");
        }
        RuntimeBackgroundTask task = tasklistPersistencePort == null
                ? null
                : tasklistPersistencePort.findBackgroundTaskById(taskId).orElse(null);
        if (task == null) {
            if (!payload.getBooleanValue("background")) {
                String reason = "foreground shell completion ignored: " + taskId;
                externalEventPort.updateStatus(event.getEventId(),
                        ExternalEventRecord.STATUS_IGNORED, null, reason);
                return new TxOutcome(EventIngestResult.ignored(event.getEventId(), reason),
                        null, null);
            }
            throw new IngestFailure(EventIngestResult.STATUS_FAILED,
                    "background task not found: " + taskId, "TASK_NOT_REGISTERED");
        }
        String parentSessionId = StringUtils.trimToNull(task.getParentSessionId());
        String parentRequestId = StringUtils.trimToNull(task.getParentRequestId());
        if (parentSessionId == null) {
            throw new IngestFailure(EventIngestResult.STATUS_FAILED,
                    "background task has no parent session: " + taskId,
                    "TASK_PARENT_MISSING");
        }
        RuntimeBackgroundTaskRegistry registry = SessionBackgroundTaskHub.getOrCreate(
                parentSessionId, parentRequestId, tasklistPersistencePort);
        RuntimeBackgroundTask current = registry.get(taskId).orElse(task);
        if (!RuntimeBackgroundTask.STATUS_RUNNING.equals(task.getStatus())
                || !RuntimeBackgroundTask.STATUS_RUNNING.equals(current.getStatus())) {
            externalEventPort.updateStatus(event.getEventId(),
                    ExternalEventRecord.STATUS_IGNORED, parentSessionId,
                    "background task already terminal: " + current.getStatus());
            return new TxOutcome(EventIngestResult.ignored(event.getEventId(),
                    "background task already terminal: " + current.getStatus()), null, parentSessionId);
        }

        String status = payload.getString("status");
        Integer exitCode = payload.getInteger("exitCode");
        String completionKind = payload.getString("completionKind");
        String output = StringUtils.defaultString(payload.getString("output"));
        if (Boolean.TRUE.equals(payload.getBoolean("syncPending"))) {
            // completion 先行、文件 settle 还在后台：明确告诉模型本地
            // 工作区可能还没看到本条命令产出的文件，别立刻断言文件不存在。
            output = output + "\n[workspace sync pending: files produced by this "
                    + "command may not be synced back yet]";
        }
        String syncWarning = payload.getString("syncWarning");
        RuntimeBackgroundTask settled = settleShellTask(
                current, status, exitCode, output, syncWarning, completionKind);
        String parentToolUseId = StringUtils.defaultIfBlank(
                settled.getParentToolUseId(), task.getParentToolUseId());
        TaskNotification notification = TaskNotification.from(settled, parentToolUseId);
        if (notification == null) {
            throw new IngestFailure(EventIngestResult.STATUS_FAILED,
                    "task notification build failed", "INGEST_FAILED");
        }
        SessionInboxItem item = sessionInboxPort.offer(SessionInboxItem.builder()
                .sessionId(parentSessionId)
                .kind(SessionInboxItem.KIND_BACKGROUND_NOTIFICATION)
                .visibility(SessionInboxItem.VISIBILITY_MODEL_ONLY)
                .state(SessionInboxItem.STATE_PENDING)
                // 同一 shell 会话多条后台命令各写一条 completion，幂等键
                // 必须带 commandId/seq，否则第二条通知被 inbox 去重吞掉。
                .idempotencyKey("background:" + taskId + ":"
                        + StringUtils.defaultIfBlank(payload.getString("commandId"),
                                String.valueOf(payload.get("seq"))))
                .payloadJson(SessionInboxPayloads.backgroundNotification(notification))
                .sourceRunId(parentRequestId)
                .build());
        if (item == null) {
            throw new IngestFailure(EventIngestResult.STATUS_FAILED,
                    "inbox offer rejected", "INGEST_FAILED");
        }
        tasklistPersistencePort.upsertBackgroundTask(parentSessionId, settled);
        externalEventPort.updateStatus(event.getEventId(),
                ExternalEventRecord.STATUS_ROUTED, parentSessionId, null);

        BooleanSupplier wake = () -> {
            applyRegistrySettlement(registry, settled);
            SessionNotificationHub.offer(
                    SessionBackgroundTaskHub.keyFor(parentSessionId, parentRequestId),
                    notification);
            BackgroundTaskWakePort wakePort = backgroundTaskWakePort;
            return wakePort != null && wakePort.onBackgroundTaskCompleted(
                    new BackgroundTaskCompletionEvent(
                            parentSessionId,
                            parentRequestId,
                            settled.getId(),
                            settled.getAgentId(),
                            settled.getChildSessionId(),
                            settled.getStatus(),
                            settled.getDescription()));
        };
        return new TxOutcome(EventIngestResult.routed(event.getEventId(), item.getId(), false),
                wake, parentSessionId);
    }

    private static RuntimeBackgroundTask settleShellTask(RuntimeBackgroundTask current,
                                                         String sessionStatus,
                                                         Integer exitCode,
                                                         String output,
                                                         String syncWarning,
                                                         String completionKind) {
        RuntimeBackgroundTask.RuntimeBackgroundTaskBuilder builder =
                current.toBuilder().endedAtMs(System.currentTimeMillis());
        if ("command".equals(completionKind)) {
            if (exitCode == null) {
                return builder.status(RuntimeBackgroundTask.STATUS_FAILED)
                        .output(output)
                        .errorMsg("shell command exit code missing")
                        .build();
            }
            if (exitCode != 0) {
                return builder.status(RuntimeBackgroundTask.STATUS_FAILED)
                        .output(output)
                        .errorMsg("shell command exited with code " + exitCode)
                        .build();
            }
            return builder.status(RuntimeBackgroundTask.STATUS_COMPLETED)
                    .output(output)
                    .build();
        }
        if ("terminated".equals(sessionStatus)) {
            return builder.status(RuntimeBackgroundTask.STATUS_STOPPED).build();
        }
        if ("lost".equals(sessionStatus)) {
            return builder.status(RuntimeBackgroundTask.STATUS_FAILED)
                    .errorMsg(StringUtils.defaultIfBlank(syncWarning, "shell session lost"))
                    .build();
        }
        if (exitCode != null && exitCode != 0) {
            return builder.status(RuntimeBackgroundTask.STATUS_FAILED)
                    .output(output)
                    .errorMsg("shell command exited with code " + exitCode)
                    .build();
        }
        return builder.status(RuntimeBackgroundTask.STATUS_COMPLETED)
                .output(output)
                .build();
    }

    private static void applyRegistrySettlement(RuntimeBackgroundTaskRegistry registry,
                                                RuntimeBackgroundTask settled) {
        if (registry == null || settled == null) {
            return;
        }
        if (RuntimeBackgroundTask.STATUS_STOPPED.equals(settled.getStatus())) {
            registry.stop(settled.getId());
        } else if (RuntimeBackgroundTask.STATUS_COMPLETED.equals(settled.getStatus())) {
            registry.complete(settled.getId(), SubAgentResult.builder()
                    .status(SubAgentResult.STATUS_COMPLETED)
                    .content(settled.getOutput())
                    .build());
        } else if (settled.getOutput() != null) {
            registry.fail(settled.getId(), SubAgentResult.builder()
                    .status(SubAgentResult.STATUS_FAILED)
                    .content(settled.getOutput())
                    .errorMsg(settled.getErrorMsg())
                    .build());
        } else {
            registry.fail(settled.getId(), settled.getErrorMsg());
        }
    }

    private TxOutcome processExternalEvent(InboundEvent event, String replaySuffix) {
        Map<String, Object> matchFields = buildMatchFields(event);
        List<Target> targets = new ArrayList<>();
        boolean hasRegistryFilter = false;
        if (InboundEvent.TRUST_INTERNAL.equals(event.getTrustLevel())
                && StringUtils.isNotBlank(event.getSubjectSessionId())) {
            targets.add(new Target(event.getSubjectSessionId().trim(),
                    normalizeDeliveryMode(event.getDeliveryMode(), InboundEvent.DELIVERY_INBOX_ONLY)));
        } else {
            List<ExternalEventSubscription> subscriptions =
                    externalEventPort.listEnabledSubscriptions(event.getSource());
            for (ExternalEventSubscription subscription : subscriptions) {
                if (subscription == null || !matchesFilter(subscription.getFilterJson(), matchFields)) {
                    continue;
                }
                hasRegistryFilter = true;
                targets.add(new Target(subscription.getTargetSessionId(),
                        normalizeDeliveryMode(subscription.getDeliveryMode(),
                                normalizeDeliveryMode(event.getDeliveryMode(),
                                        InboundEvent.DELIVERY_INBOX_ONLY))));
            }
        }
        if (InboundEvent.SOURCE_GENERIC.equals(event.getSource()) && !hasRegistryFilter
                && targets.isEmpty()) {
            throw new IngestFailure(EventIngestResult.STATUS_REJECTED,
                    "unregistered generic webhook event type: " + event.getType(),
                    "INVALID_EVENT");
        }
        if (targets.isEmpty()) {
            externalEventPort.updateStatus(event.getEventId(),
                    ExternalEventRecord.STATUS_IGNORED, null, "no matching subscription");
            return new TxOutcome(EventIngestResult.ignored(event.getEventId(),
                    "no matching subscription"), null, null);
        }

        Map<String, String> effectiveModes = new LinkedHashMap<>();
        for (Target target : targets) {
            String existing = effectiveModes.get(target.sessionId);
            if (existing == null || InboundEvent.DELIVERY_WAKE_NOW.equals(target.deliveryMode)) {
                effectiveModes.put(target.sessionId, target.deliveryMode);
            }
        }

        String inboxPayload = SessionInboxPayloads.externalEvent(
                event.getEventId(),
                event.getSource(),
                event.getType(),
                event.getSummary(),
                event.getPayloadJson(),
                event.getTrustLevel(),
                event.getOccurredAtMs());
        List<String> inboxedSessions = new ArrayList<>();
        List<String> wakeSessions = new ArrayList<>();
        Long firstItemId = null;
        for (Map.Entry<String, String> entry : effectiveModes.entrySet()) {
            String sessionId = entry.getKey();
            if (executionLedgerReadRepository != null
                    && executionLedgerReadRepository.querySessionEntity(sessionId) == null) {
                log.warn("external event target session not found eventId={} sessionId={}",
                        event.getEventId(), sessionId);
                continue;
            }
            String key = "ext:" + event.getSource() + ":" + event.getEventId()
                    + ":" + sessionId + (replaySuffix == null ? "" : replaySuffix);
            SessionInboxItem item = sessionInboxPort.offer(SessionInboxItem.builder()
                    .sessionId(sessionId)
                    .kind(SessionInboxItem.KIND_EXTERNAL_EVENT)
                    .visibility(SessionInboxItem.VISIBILITY_MODEL_ONLY)
                    .state(SessionInboxItem.STATE_PENDING)
                    .idempotencyKey(key)
                    .payloadJson(inboxPayload)
                    .build());
            if (item == null) {
                log.warn("external event inbox offer rejected eventId={} sessionId={}",
                        event.getEventId(), sessionId);
                continue;
            }
            if (firstItemId == null) {
                firstItemId = item.getId();
            }
            inboxedSessions.add(sessionId);
            if (InboundEvent.DELIVERY_WAKE_NOW.equals(entry.getValue())) {
                wakeSessions.add(sessionId);
            }
        }
        if (inboxedSessions.isEmpty()) {
            throw new IngestFailure(EventIngestResult.STATUS_FAILED,
                    "no valid target session for event", "TARGET_SESSION_MISSING");
        }
        externalEventPort.updateStatus(event.getEventId(),
                ExternalEventRecord.STATUS_ROUTED, inboxedSessions.get(0), null);
        String wakeSessionId = wakeSessions.isEmpty() ? null : wakeSessions.get(0);
        BooleanSupplier wake = wakeSessions.isEmpty() ? null : () -> {
            BackgroundTaskWakePort wakePort = backgroundTaskWakePort;
            if (wakePort == null) {
                return false;
            }
            boolean any = false;
            for (String sessionId : wakeSessions) {
                any |= wakePort.onInboxChanged(sessionId);
            }
            return any;
        };
        return new TxOutcome(EventIngestResult.routed(event.getEventId(), firstItemId, false),
                wake, wakeSessionId);
    }

    private Map<String, Object> buildMatchFields(InboundEvent event) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("source", event.getSource());
        fields.put("eventType", event.getType());
        fields.put("type", event.getType());
        JSONObject payload = parsePayload(event.getPayloadJson());
        for (String key : payload.keySet()) {
            fields.putIfAbsent(key, payload.get(key));
        }
        return fields;
    }

    private boolean matchesFilter(String filterJson, Map<String, Object> fields) {
        if (StringUtils.isBlank(filterJson)) {
            return true;
        }
        JSONObject filter;
        try {
            filter = JSON.parseObject(filterJson);
        } catch (Exception e) {
            log.warn("event subscription filter is not valid JSON: {}", filterJson);
            return false;
        }
        if (filter == null || filter.isEmpty()) {
            return true;
        }
        for (String key : filter.keySet()) {
            Object expected = filter.get(key);
            Object actual = fields.get(key);
            if (expected == null) {
                continue;
            }
            if (actual == null || !String.valueOf(expected).equals(String.valueOf(actual))) {
                return false;
            }
        }
        return true;
    }

    private <T> T inTransaction(Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        return template.execute(status -> action.get());
    }

    private <T> T inRequiresNew(Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template.execute(status -> action.get());
    }

    private InboundEvent normalize(InboundEvent event, String forcedTrustLevel) {
        if (event == null) {
            return null;
        }
        String trust = StringUtils.defaultIfBlank(forcedTrustLevel, event.getTrustLevel());
        if (StringUtils.isBlank(trust)) {
            trust = InboundEvent.TRUST_UNTRUSTED_EXTERNAL;
        }
        String deliveryMode = normalizeDeliveryMode(event.getDeliveryMode(),
                InboundEvent.SOURCE_SHELL.equals(event.getSource())
                        ? InboundEvent.DELIVERY_WAKE_NOW
                        : InboundEvent.DELIVERY_INBOX_ONLY);
        return InboundEvent.builder()
                .eventId(StringUtils.trimToNull(event.getEventId()))
                .idempotencyKey(StringUtils.trimToNull(event.getIdempotencyKey()))
                .source(StringUtils.trimToNull(event.getSource()))
                .type(StringUtils.trimToNull(event.getType()))
                .occurredAtMs(event.getOccurredAtMs() > 0
                        ? event.getOccurredAtMs() : System.currentTimeMillis())
                .subjectSessionId(InboundEvent.TRUST_INTERNAL.equals(trust)
                        ? StringUtils.trimToNull(event.getSubjectSessionId()) : null)
                .subjectRequestId(StringUtils.trimToNull(event.getSubjectRequestId()))
                .subjectTaskId(StringUtils.trimToNull(event.getSubjectTaskId()))
                .summary(event.getSummary())
                .payloadJson(StringUtils.defaultIfBlank(event.getPayloadJson(), "{}"))
                .trustLevel(trust)
                .deliveryMode(deliveryMode)
                .build();
    }

    private String validate(InboundEvent event) {
        if (event == null) {
            return "event is required";
        }
        if (StringUtils.isBlank(event.getEventId()) || event.getEventId().length() > 64) {
            return "eventId is required and must be <= 64 chars";
        }
        if (StringUtils.isBlank(event.getIdempotencyKey()) || event.getIdempotencyKey().length() > 160) {
            return "idempotencyKey is required and must be <= 160 chars";
        }
        if (StringUtils.isBlank(event.getSource()) || event.getSource().length() > 32) {
            return "source is required and must be <= 32 chars";
        }
        if (StringUtils.isBlank(event.getType()) || event.getType().length() > 64) {
            return "type is required and must be <= 64 chars";
        }
        int maxBytes = InboundEvent.TRUST_INTERNAL.equals(event.getTrustLevel())
                ? MAX_INTERNAL_PAYLOAD_BYTES : MAX_EXTERNAL_PAYLOAD_BYTES;
        int payloadBytes = StringUtils.defaultString(event.getPayloadJson())
                .getBytes(StandardCharsets.UTF_8).length;
        if (payloadBytes > maxBytes) {
            return "payload too large: " + payloadBytes + " bytes > " + maxBytes;
        }
        if (InboundEvent.SOURCE_GENERIC.equals(event.getSource())
                && StringUtils.isBlank(event.getSummary())) {
            return "generic webhook summary is required";
        }
        return null;
    }

    private JSONObject parsePayload(String payloadJson) {
        if (StringUtils.isBlank(payloadJson)) {
            return new JSONObject();
        }
        try {
            JSONObject parsed = JSON.parseObject(payloadJson);
            return parsed == null ? new JSONObject() : parsed;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static String normalizeDeliveryMode(String raw, String fallback) {
        if (InboundEvent.DELIVERY_WAKE_NOW.equalsIgnoreCase(StringUtils.trimToEmpty(raw))) {
            return InboundEvent.DELIVERY_WAKE_NOW;
        }
        if (InboundEvent.DELIVERY_INBOX_ONLY.equalsIgnoreCase(StringUtils.trimToEmpty(raw))
                || InboundEvent.DELIVERY_BATCH.equalsIgnoreCase(StringUtils.trimToEmpty(raw))) {
            // 首版不实现 BATCH 聚合，按 INBOX_ONLY 落库，避免每条事件都唤醒一轮。
            return InboundEvent.DELIVERY_INBOX_ONLY;
        }
        return fallback;
    }

    private static String truncate(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, maxChars);
    }

    private record Target(String sessionId, String deliveryMode) {
    }

    private record TxOutcome(EventIngestResult result,
                             BooleanSupplier wakeAction,
                             String wakeSessionId) {
    }

    private static final class IngestFailure extends RuntimeException {
        private final String resultStatus;
        private final String errorCode;

        private IngestFailure(String resultStatus, String message, String errorCode) {
            super(message);
            this.resultStatus = resultStatus;
            this.errorCode = errorCode;
        }
    }
}
