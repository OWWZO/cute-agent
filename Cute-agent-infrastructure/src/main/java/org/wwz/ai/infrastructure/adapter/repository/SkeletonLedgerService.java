package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionUpsertRecord;
import org.wwz.ai.infrastructure.dao.cute.ISkeletonLedgerDao;

import java.util.UUID;

/**
 * spec 034 第 1 批骨架写入：会话身份（sessions + agent_agents）与执行链路
 * canonical 记录（runtime_requests / runtime_events / agent_runtime_state /
 * runtime_outbox）。消息正文与上下文条目由上下文链单写（第 2 批），
 * 骨架不再复制 user/final 正文、不再分配 context seq。
 *
 * <p>与旧账本（dialogue_run / llm_invocation / tool_invocation）同事务写入；
 * 旧表在后续批次逐个退役，本批不做双写兼容层，骨架是新真相源的起点。
 * 幂等：event idempotency_key 由 run 标识确定性派生，重复结算不双写。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkeletonLedgerService {

    private final ISkeletonLedgerDao skeletonDao;

    /** 会话 upsert 后同步 agent 身份行；返回 agent_id。 */
    @Transactional
    public String ensureAgent(DialogueSessionUpsertRecord record, String agentStatus) {
        if (skeletonDao == null || record == null || record.getSessionId() == null) {
            return null;
        }
        String agentId = skeletonDao.queryAgentIdBySessionId(record.getSessionId());
        if (agentId == null) {
            agentId = UUID.randomUUID().toString();
            skeletonDao.insertAgent(agentId, record.getUserId(), record.getSessionId(),
                    record.getRootSessionId() == null ? record.getSessionId() : record.getRootSessionId(),
                    kindOf(record.getSessionKind()), record.getParentSessionId(),
                    record.getSubAgentType(), record.getMainAgentKey(), record.getModel(),
                    record.getThinking(), record.getThinkingEffort(), record.getCollaborationMode(),
                    record.getPromptVersion(), record.getPromptHash(), record.getPromptSnapshot(),
                    agentStatus == null ? "idle" : agentStatus);
            agentId = skeletonDao.queryAgentIdBySessionId(record.getSessionId());
        } else {
            skeletonDao.syncAgent(record.getSessionId(), record.getUserId(),
                    record.getSubAgentType(), record.getMainAgentKey(), record.getModel(),
                    record.getThinking(), record.getThinkingEffort(), record.getCollaborationMode(),
                    record.getPromptVersion(), record.getPromptHash(), record.getPromptSnapshot(),
                    agentStatus);
        }
        if (agentId != null) {
            skeletonDao.bindSessionRootAgent(record.getSessionId(), agentId);
            skeletonDao.insertRuntimeStateIfAbsent(agentId, record.getUserId());
        }
        return agentId;
    }

    public void updateAgentStatus(String sessionId, int runStatus) {
        if (skeletonDao == null) {
            return;
        }
        skeletonDao.updateAgentStatus(sessionId, statusOf(runStatus));
    }

    /** run 启动：request + 事件 + outbox，同事务。用户消息正文由上下文链追加。 */
    @Transactional
    public void onRunStart(DialogueRun run) {
        if (skeletonDao == null || run == null || run.getSessionId() == null) {
            return;
        }
        String agentId = skeletonDao.queryAgentIdBySessionId(run.getSessionId());
        if (agentId == null) {
            log.warn("骨架写入跳过：会话无 agent 身份 sessionId={}", run.getSessionId());
            return;
        }
        String owner = run.getUserId();
        String requestId = run.getRequestId() == null ? run.getRunUid() : run.getRequestId();
        skeletonDao.insertRuntimeStateIfAbsent(agentId, owner);
        skeletonDao.insertRequest(requestId, owner, run.getSessionId(), agentId,
                run.getTriggerSource() == null ? "web" : run.getTriggerSource());
        long eventSeq = appendEvent(owner, "message", "user_message", run.getSessionId(), agentId,
                requestId, null, "user", "run-start:" + run.getRunUid());
        skeletonDao.advanceEventWatermark(agentId, eventSeq);
        skeletonDao.insertOutbox(UUID.randomUUID().toString(), owner, eventSeq, "timeline");
    }

    /** run 结束：事件 + outbox + agent 状态。最终回复正文由上下文链追加。 */
    @Transactional
    public void onRunFinish(DialogueRun run) {
        if (skeletonDao == null || run == null || run.getSessionId() == null) {
            return;
        }
        String agentId = skeletonDao.queryAgentIdBySessionId(run.getSessionId());
        if (agentId == null) {
            return;
        }
        String owner = run.getUserId();
        String requestId = run.getRequestId() == null ? run.getRunUid() : run.getRequestId();
        skeletonDao.insertRuntimeStateIfAbsent(agentId, owner);
        long eventSeq = appendEvent(owner, "message", "assistant_final", run.getSessionId(), agentId,
                requestId, null, "assistant", "run-finish:" + run.getRunUid());
        skeletonDao.advanceEventWatermark(agentId, eventSeq);
        skeletonDao.insertOutbox(UUID.randomUUID().toString(), owner, eventSeq, "timeline");
        if (run.getStatus() != null) {
            skeletonDao.updateAgentStatus(run.getSessionId(), statusOf(run.getStatus()));
        }
    }

    /** 工具/LLM 事件（正文第 3 批迁 canonical 表；上下文条目由上下文链写）。 */
    @Transactional
    public void onToolOrLlm(String owner, String sessionId, String requestId, String runId,
                            String itemKind, String toolCallId, String toolName, Boolean success,
                            String idempotencyKey) {
        if (skeletonDao == null || sessionId == null) {
            return;
        }
        String agentId = skeletonDao.queryAgentIdBySessionId(sessionId);
        if (agentId == null) {
            return;
        }
        skeletonDao.insertRuntimeStateIfAbsent(agentId, owner);
        String eventKind = itemKind.startsWith("tool") ? "tool" : "llm";
        long eventSeq = appendEvent(owner, eventKind, itemKind, sessionId, agentId,
                requestId, null, "tool".equals(eventKind) ? "tool" : "assistant", idempotencyKey);
        skeletonDao.advanceEventWatermark(agentId, eventSeq);
        skeletonDao.insertOutbox(UUID.randomUUID().toString(), owner, eventSeq, "timeline");
    }

    private long appendEvent(String owner, String kind, String name, String sessionId, String agentId,
                             String requestId, String messageId, String role, String idempotencyKey) {
        skeletonDao.insertEvent(UUID.randomUUID().toString(), owner, kind, name, sessionId, agentId,
                requestId, messageId, "web", role, idempotencyKey, null);
        return skeletonDao.queryLastInsertId();
    }



    static String kindOf(String sessionKind) {
        if ("subagent".equals(sessionKind)) {
            return "subagent";
        }
        if (sessionKind == null || "conversation".equals(sessionKind)) {
            return "main";
        }
        return "unknown";
    }

    /** 旧 run 状态码：0 running/1 success/2 failed/3 timeout/4 stopped/5 waiting。 */
    static String statusOf(int runStatus) {
        return switch (runStatus) {
            case 0 -> "running";
            case 1 -> "completed";
            case 2, 3 -> "failed";
            case 4 -> "cancelled";
            case 5 -> "waiting";
            default -> "idle";
        };
    }
}
