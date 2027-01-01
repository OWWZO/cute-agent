package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.ledger.ISubagentLedgerRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.entity.ToolInvocation;
import org.wwz.ai.infrastructure.dao.cute.IRuntimeLedgerDao;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * spec 034 第 3 批：工具/LLM canonical 侧表、子 Agent spawn 与唤醒轮次、
 * 祖先闭包、进度投影、guidance 排队合并、recovery generation 与 work lease。
 *
 * <p>子 Agent 唤醒沿用上一轮审批：新一轮 spawn 记录 approval_reuse_from_run_no，
 * 不重复弹审批卡；旧 run_no 报告行不可变，新报告写新行。
 * 并发指导先进 mailbox 排队，唤醒时合并为一轮。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class Batch3LedgerService implements ISubagentLedgerRepository {

    private final IRuntimeLedgerDao runtimeDao;

    /** 工具调用落账：输出侧表 + 子 Agent spawn/progress（有子会话身份时）。 */
    @Transactional
    public void onToolInvocation(ToolInvocation invocation, DialogueRun run) {
        if (runtimeDao == null || invocation == null || invocation.getId() == null) {
            return;
        }
        String owner = run == null ? null : run.getUserId();
        runtimeDao.backfillToolCallIdentity(invocation.getId(), owner,
                run == null ? null : run.getSessionId(), run == null ? null : run.getRequestId());
        runtimeDao.upsertToolOutput(invocation.getId(), invocation.getToolCallId(), owner,
                invocation.getStatus(), invocation.getToolResult(),
                invocation.getModelContentJson(), invocation.getErrorMsg());
        // spawn 只由 agent 派发工具记首轮；send_message 唤醒由 SendMessageTool
        // 显式 wakeSpawn 记新轮次，避免同一唤醒被工具账本误记成旧轮次完成。
        if ("agent".equals(invocation.getToolName())
                && invocation.getChildSessionId() != null && !invocation.getChildSessionId().isBlank()
                && run != null) {
            String childAgentId = normalizeAgentId(
                    firstNonBlank(invocation.getSubAgentId(), invocation.getChildSessionId()));
            boolean asyncLaunched = invocation.getToolResult() != null
                    && invocation.getToolResult().contains("async_launched");
            String status = asyncLaunched ? "running" : spawnStatus(invocation.getStatus());
            recordSpawn(owner, normalizeAgentId(run.getSessionId()), childAgentId, run.getSessionId(),
                    invocation.getChildSessionId(), run.getRequestId(), invocation.getChildRequestId(),
                    invocation.getToolCallId(), invocation.getSubAgentType(),
                    invocation.getSubAgentDescription(),
                    status,
                    "running".equals(status) ? null : invocation.getToolResult());
        }
    }

    /** LLM 落账：token usage / provider state / reasoning 三侧表隔离写入。 */
    @Transactional
    public void onLlmInvocation(LlmInvocation invocation, DialogueRun run) {
        if (runtimeDao == null || invocation == null || invocation.getId() == null) {
            return;
        }
        if (run != null) {
            runtimeDao.backfillLlmCallIdentity(invocation.getId(), run.getUserId(),
                    run.getSessionId(), run.getRequestId());
        }
        runtimeDao.upsertTokenUsage(invocation);
        if (invocation.getProviderStateJson() != null || invocation.getProviderRequestId() != null
                || invocation.getSystemFingerprint() != null) {
            runtimeDao.upsertProviderState(invocation);
        }
        if (invocation.getReasoningContent() != null && !invocation.getReasoningContent().isBlank()) {
            runtimeDao.upsertReasoning(invocation);
        }
    }

    /**
     * 记录一轮 spawn：首派 run_no=1；唤醒 run_no 递增并沿用上一轮审批。
     * 同一 childAgentId+run_no 重复记录只更新状态，不覆盖旧报告。
     *
     * @return 本轮 run_no
     */
    @Transactional
    public int recordSpawn(String owner, String parentAgentId, String childAgentId,
                           String parentSessionId, String childSessionId,
                           String parentRequestId, String childRequestId,
                           String spawnToolCallId, String agentType, String promptText,
                           String status, String finalResponseText) {
        if (runtimeDao == null || childAgentId == null || childAgentId.isBlank()) {
            return 1;
        }
        Integer max = runtimeDao.queryMaxSpawnRunNo(childAgentId);
        boolean wake = max != null && max >= 1 && "running".equals(status)
                && childRequestId != null && !childRequestId.isBlank();
        int runNo = wake ? max + 1 : (max == null ? 1 : max);
        Integer approvalReuse = runNo > 1 ? runNo - 1 : null;
        runtimeDao.insertSpawn(UUID.randomUUID().toString(), owner,
                normalizeAgentId(firstNonBlank(parentAgentId, parentSessionId)), childAgentId,
                parentSessionId, childSessionId, parentRequestId, childRequestId,
                spawnToolCallId, agentType, promptText, status, runNo, approvalReuse);
        recordAncestors(owner, parentAgentId, childAgentId);
        runtimeDao.upsertProgress(childAgentId, owner,
                normalizeAgentId(firstNonBlank(parentAgentId, parentSessionId)),
                parentSessionId, childSessionId, status, promptText, null, runNo);
        if (finalResponseText != null && !"running".equals(status)) {
            runtimeDao.completeSpawn(childAgentId, runNo, status, finalResponseText);
        }
        return runNo;
    }

    /** 显式唤醒：新 run_no、沿用上一轮审批、旧报告不变。 */
    @Override
    @Transactional
    public int wakeSpawn(String owner, String parentAgentId, String childAgentId,
                         String parentSessionId, String childSessionId,
                         String parentRequestId, String childRequestId,
                         String agentType, String guidanceText) {
        if (runtimeDao == null || childAgentId == null || childAgentId.isBlank()) {
            return 0;
        }
        Integer max = runtimeDao.queryMaxSpawnRunNo(childAgentId);
        int runNo = (max == null ? 0 : max) + 1;
        Integer approvalReuse = max == null || max < 1 ? null : max;
        runtimeDao.insertSpawn(UUID.randomUUID().toString(), owner,
                normalizeAgentId(firstNonBlank(parentAgentId, parentSessionId)), childAgentId,
                parentSessionId, childSessionId, parentRequestId, childRequestId,
                null, agentType, guidanceText, "running", runNo, approvalReuse);
        recordAncestors(owner, parentAgentId, childAgentId);
        runtimeDao.upsertProgress(childAgentId, owner,
                normalizeAgentId(firstNonBlank(parentAgentId, parentSessionId)),
                parentSessionId, childSessionId, "running", guidanceText, null, runNo);
        return runNo;
    }

    private void recordAncestors(String owner, String parentAgentId, String childAgentId) {
        parentAgentId = normalizeAgentId(parentAgentId);
        if (parentAgentId == null || parentAgentId.isBlank()
                || parentAgentId.equals(childAgentId)) {
            return;
        }
        runtimeDao.insertAncestor(childAgentId, parentAgentId, owner, 1);
        for (Map<String, Object> row : runtimeDao.queryAncestors(parentAgentId)) {
            Object ancestor = row.get("ancestor_agent_id");
            Object distance = row.get("distance");
            if (ancestor != null && distance instanceof Number n) {
                runtimeDao.insertAncestor(childAgentId, String.valueOf(ancestor), owner,
                        n.intValue() + 1);
            }
        }
    }

    @Override
    public List<Map<String, Object>> listSpawns(String ownerUserId, String parentSessionId) {
        if (runtimeDao == null || ownerUserId == null || parentSessionId == null) {
            return List.of();
        }
        List<Map<String, Object>> rows = runtimeDao.querySpawnsByParentSession(ownerUserId, parentSessionId, 200);
        return rows == null ? List.of() : rows;
    }

    @Override
    public List<Map<String, Object>> listProgress(String ownerUserId, String parentSessionId) {
        if (runtimeDao == null || ownerUserId == null || parentSessionId == null) {
            return List.of();
        }
        List<Map<String, Object>> rows = runtimeDao.queryProgressByParentSession(ownerUserId, parentSessionId);
        return rows == null ? List.of() : rows;
    }

    @Override
    public Map<String, Object> requestCausality(String childSessionId) {
        if (runtimeDao == null || childSessionId == null) {
            return Map.of();
        }
        Map<String, Object> row = runtimeDao.queryRequestCausality(childSessionId);
        return row == null ? Map.of() : row;
    }

    @Override
    public List<Map<String, Object>> listReports(String ownerUserId, String childAgentId) {
        if (runtimeDao == null || ownerUserId == null || childAgentId == null) {
            return List.of();
        }
        List<Map<String, Object>> rows = runtimeDao.querySpawnReports(ownerUserId, childAgentId);
        return rows == null ? List.of() : rows;
    }

    /** 子 Agent 完成回传：最新轮次收口，旧轮次报告不覆盖。 */
    @Override
    @Transactional
    public void completeLatestSpawn(String childAgentId, String status, String finalResponseText) {
        if (runtimeDao == null || childAgentId == null || childAgentId.isBlank()) {
            return;
        }
        Integer max = runtimeDao.queryMaxSpawnRunNo(childAgentId);
        if (max == null || max < 1) {
            return;
        }
        runtimeDao.completeSpawn(childAgentId, max,
                status == null || status.isBlank() ? "completed" : status, finalResponseText);
        runtimeDao.upsertProgress(childAgentId, null, null, null, null,
                status == null || status.isBlank() ? "completed" : status, null, null, max);
    }

    /** 整树取消范围：根 Agent 全部后代（ancestors 闭包）。 */
    @Override
    public List<String> descendantAgentIds(String rootAgentId) {
        if (runtimeDao == null || rootAgentId == null) {
            return List.of();
        }
        List<String> ids = runtimeDao.queryDescendantAgentIds(rootAgentId);
        return ids == null ? List.of() : ids;
    }

    /** 并发指导排队：进 mailbox，返回排队位置（1 起）。 */
    @Override
    @Transactional
    public int queueGuidance(String owner, String sessionId, String agentId, String guidanceText) {
        if (runtimeDao == null || sessionId == null || guidanceText == null || guidanceText.isBlank()) {
            return 0;
        }
        long ordinal = System.currentTimeMillis();
        String payload = "{\"guidance\":" + jsonString(guidanceText) + "}";
        runtimeDao.insertGuidance(UUID.randomUUID().toString(), owner, sessionId, agentId,
                ordinal, "guidance:" + sessionId + ":" + ordinal + ":" + UUID.randomUUID(), payload);
        return runtimeDao.countQueuedGuidance(sessionId, agentId);
    }

    /**
     * 取出并合并排队指导为一轮文本，标记已合并（terminal），不重复投递。
     * 无排队指导返回 null。
     */
    @Override
    @Transactional
    public String drainMergedGuidance(String sessionId, String agentId) {
        if (runtimeDao == null || sessionId == null) {
            return null;
        }
        return mergeAndMarkGuidance(runtimeDao.queryQueuedGuidance(sessionId, agentId));
    }

    /** 运行中子 Agent loop 边界主动 drain（审计修复）：不依赖 send_message。 */
    @Override
    @Transactional
    public String drainMergedGuidanceForAgent(String agentId) {
        if (runtimeDao == null || agentId == null || agentId.isBlank()) {
            return null;
        }
        return mergeAndMarkGuidance(runtimeDao.queryQueuedGuidanceByAgent(agentId));
    }

    private String mergeAndMarkGuidance(List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        List<String> texts = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Object payload = row.get("payload_json");
            String text = extractGuidance(payload == null ? null : String.valueOf(payload));
            if (text != null && !text.isBlank()) {
                texts.add(text);
            }
            Object id = row.get("legacy_id");
            if (id instanceof Number n) {
                ids.add(n.longValue());
            }
        }
        if (!ids.isEmpty()) {
            runtimeDao.markGuidanceMerged(ids);
        }
        return texts.isEmpty() ? null : mergeGuidanceTexts(texts);
    }

    /** run 启动：recovery generation 递增登记，旧代际进程不再接管。 */
    @Transactional
    public int onRunStart(DialogueRun run) {
        if (runtimeDao == null || run == null || run.getSessionId() == null) {
            return 1;
        }
        Integer max = runtimeDao.queryMaxRecoveryGeneration(run.getSessionId());
        int generation = (max == null ? 0 : max) + 1;
        runtimeDao.insertRecoveryOwner(UUID.randomUUID().toString(), run.getUserId(), "run",
                run.getSessionId(), run.getSessionId(), generation, run.getBootId());
        if (run.getRunUid() != null) {
            runtimeDao.claimWorkLease(run.getRunUid(),
                    firstNonBlank(run.getBootId(), "run"), 120);
        }
        return generation;
    }

    @Transactional
    public void onRunFinish(DialogueRun run) {
        if (runtimeDao == null || run == null || run.getSessionId() == null) {
            return;
        }
        Integer max = runtimeDao.queryMaxRecoveryGeneration(run.getSessionId());
        if (max != null) {
            runtimeDao.terminalizeRecoveryOwner(run.getSessionId(), max,
                    SkeletonLedgerService.statusOf(run.getStatus() == null ? 1 : run.getStatus()));
        }
    }

    // 恢复判定只保留领域 RecoveryDecision.decide 一处实现，
    // 生产调用方为 RunSettlementWatchdog（心跳租约门控）；
    // 启动对账走 BackgroundRunReconciler。此处不再留静态转发包装。
    /** 合并多条指导为一轮：按序编号，单条原样返回。 */
    public static String mergeGuidanceTexts(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return null;
        }
        if (texts.size() == 1) {
            return texts.get(0);
        }
        StringBuilder sb = new StringBuilder("合并的追加指导（共 ").append(texts.size()).append(" 条）：");
        for (int i = 0; i < texts.size(); i++) {
            sb.append("\n").append(i + 1).append(". ").append(texts.get(i));
        }
        return sb.toString();
    }

    static String extractGuidance(String payloadJson) {
        if (payloadJson == null) {
            return null;
        }
        String marker = "\"guidance\":\"";
        int start = payloadJson.indexOf(marker);
        if (start < 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = start + marker.length(); i < payloadJson.length(); i++) {
            char c = payloadJson.charAt(i);
            if (c == '\\' && i + 1 < payloadJson.length()) {
                char next = payloadJson.charAt(++i);
                sb.append(switch (next) {
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    case 'r' -> '\r';
                    default -> next;
                });
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static String jsonString(String text) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    private static String spawnStatus(Integer statusCode) {
        if (statusCode == null || statusCode == 0) {
            return "running";
        }
        return statusCode == 1 ? "completed" : "failed";
    }

    /**
     * ancestors/spawn 的 id 空间统一为运行时 agentId：子会话 id 是
     * {@code sub_<agentId>} 确定性派生，混写会让整树取消查不到孙 Agent。
     * 根会话无 agentId 时保留 sessionId 作为根标识。
     */
    static String normalizeAgentId(String id) {
        if (id == null) {
            return null;
        }
        String trimmed = id.trim();
        return trimmed.startsWith("sub_") && trimmed.length() > 4
                ? trimmed.substring(4) : trimmed;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }
}
