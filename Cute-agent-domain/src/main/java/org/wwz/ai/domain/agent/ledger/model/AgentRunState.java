package org.wwz.ai.domain.agent.ledger.model;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * run 级运行态上下文。
 */
@Getter
@Setter
@ToString
@EqualsAndHashCode(of = {"runId", "runUid"})
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentRunState {

    private Long runId;

    private String runUid;

    @Builder.Default
    @ToString.Exclude
    @Setter(AccessLevel.NONE)
    private AtomicInteger nextLlmInvocationSeq = new AtomicInteger(1);

    @Builder.Default
    @ToString.Exclude
    @Setter(AccessLevel.NONE)
    private ConcurrentMap<String, Long> toolInvocationIdByToolCallId = new ConcurrentHashMap<>();

    @Builder.Default
    @ToString.Exclude
    @Setter(AccessLevel.NONE)
    private ThreadLocal<String> currentAgentNameHolder = new ThreadLocal<>();

    @Builder.Default
    @ToString.Exclude
    @Setter(AccessLevel.NONE)
    private ThreadLocal<Integer> currentStepNoHolder = new ThreadLocal<>();

    @Builder.Default
    @ToString.Exclude
    @Setter(AccessLevel.NONE)
    private ThreadLocal<Long> currentLlmInvocationIdHolder = new ThreadLocal<>();

    /**
     * 评测模式下账本写入失败必须中止当前 run，不能静默返回“成功但没有证据”。
     * 默认关闭以保持线上 fail-open；仅 benchmark runner 显式开启。
     */
    @Builder.Default
    private boolean strictLedgerWrites = false;

    /**
     * 当前 run 内供应商真实返回的 token 累计值；按 AgentRunState 隔离，
     * 避免并行子 Agent 共用 RunBudget 时互相污染。
     */
    @Builder.Default
    @ToString.Exclude
    @Setter(AccessLevel.NONE)
    private AtomicLong tokenUsageTotal = new AtomicLong();

    @Builder.Default
    @ToString.Exclude
    @Setter(AccessLevel.NONE)
    private AtomicBoolean tokenUsageRecorded = new AtomicBoolean(false);

    public void recordTokenUsage(Integer tokens) {
        if (tokens == null || tokens < 0) {
            return;
        }
        tokenUsageTotal.addAndGet(tokens);
        tokenUsageRecorded.set(true);
    }

    /** 无真实用量时返回 null，不把“未知”伪装成 0。 */
    public Integer getTotalTokens() {
        if (!tokenUsageRecorded.get()) {
            return null;
        }
        long total = tokenUsageTotal.get();
        return total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
    }

    /**
     * 申请下一个全局递增的 LLM 顺序号。
     */
    public int nextInvocationSeq() {
        return nextLlmInvocationSeq.getAndIncrement();
    }

    /**
     * 标记当前线程的执行位置。
     */
    public void markExecutionPosition(String agentName, Integer stepNo) {
        currentAgentNameHolder.set(agentName);
        currentStepNoHolder.set(stepNo);
    }

    /** 清理任务线程上的 agent/step 视图，避免线程复用时串联上一个任务。 */
    public void clearExecutionPosition() {
        currentAgentNameHolder.remove();
        currentStepNoHolder.remove();
    }

    /**
     * 绑定当前线程的 LLM invocation。
     */
    public void bindCurrentLlmInvocationId(Long llmInvocationId) {
        currentLlmInvocationIdHolder.set(llmInvocationId);
    }

    /**
     * 清理当前线程的 LLM invocation 视图。
     */
    public void clearCurrentLlmInvocationId() {
        currentLlmInvocationIdHolder.remove();
    }

    /**
     * 合并 toolCallId 到 invocationId 的映射。
     */
    public void bindToolInvocationIds(Map<String, Long> mapping) {
        if (mapping == null || mapping.isEmpty()) {
            return;
        }
        toolInvocationIdByToolCallId.putAll(mapping);
    }

    /**
     * 读取指定 toolCallId 的账本ID。
     */
    public Long resolveToolInvocationId(String toolCallId) {
        return toolCallId == null ? null : toolInvocationIdByToolCallId.get(toolCallId);
    }

    public String getCurrentAgentName() {
        return currentAgentNameHolder.get();
    }

    public Integer getCurrentStepNo() {
        return currentStepNoHolder.get();
    }

    public Long getCurrentLlmInvocationId() {
        return currentLlmInvocationIdHolder.get();
    }
}
