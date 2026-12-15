package org.wwz.ai.domain.agent.runtime.subagent;

import lombok.Builder;
import lombok.Data;

/**
 * 子 Agent 终结结果。
 */
@Data
@Builder
public class SubAgentResult {

    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_FAILED = "failed";
    /** 本轮已给出候选回复，但名下仍有后台工作，暂不向父 Agent 回传。 */
    public static final String STATUS_WAITING = "waiting";
    public static final String STATUS_STOPPED = "stopped";
    public static final String ERROR_DIRECT_CHILD_LIMIT = "DIRECT_CHILD_LIMIT";
    public static final String ERROR_MAX_DEPTH = "MAX_DEPTH";
    public static final String ERROR_PARENT_CANCELLED = "PARENT_CANCELLED";
    public static final String ERROR_INVALID_PROMPT = "INVALID_PROMPT";
    public static final String ERROR_PARENT_TOOLS_MISSING = "PARENT_TOOLS_MISSING";
    public static final String ERROR_CHILD_SESSION_PERSIST_FAILED = "CHILD_SESSION_PERSIST_FAILED";
    public static final String ERROR_CONCURRENCY_LIMIT = "CONCURRENCY_LIMIT";
    public static final String ERROR_INTERRUPTED = "INTERRUPTED";

    private String status;
    /** 只有真实子 Agent 已经进入创建生命周期后才为 true。 */
    private boolean agentCreated;
    /** 只有真实身份存在且当前状态可以通过 SendMessage 恢复/指导时才为 true。 */
    private boolean resumable;
    /** 是否建议模型稍后重新派发或重试本次操作。 */
    private boolean retryable;
    private String errorCode;
    private String agentId;
    private String agentType;
    private String description;
    private String prompt;
    /**
     * 子 Agent 对应的真实子会话 ID（{@code sub_{agentId}}）。
     * 落库失败时可能为 null —— 前端据此判断是否可打开只读子会话详情。
     */
    private String childSessionId;
    /** 子 Agent 本轮真实 run requestId；父工具卡据此直接订阅子会话轨迹。 */
    private String childRequestId;
    /** 回传主 Agent 的结论文本 */
    private String content;
    private int totalToolUseCount;
    private long totalDurationMs;
    /** 仅当子会话账本/模型返回真实 token 用量时填写；未知时保持 null。 */
    private Integer totalTokens;
    private String errorMsg;
    /**
     * 本轮结束时工作记忆是否成功写入（三态）：{@code true}=已写入，{@code false}=写入失败，
     * {@code null}=未尝试/未知。resume 前主 Agent 应检查此标记，不得把 null 当作失败或成功。
     */
    private Boolean memoryPersisted;

    public boolean isCompleted() {
        return STATUS_COMPLETED.equals(status);
    }

    public boolean isWaiting() {
        return STATUS_WAITING.equals(status);
    }

    public boolean isStopped() {
        return STATUS_STOPPED.equals(status);
    }
}
