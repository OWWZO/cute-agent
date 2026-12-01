package org.wwz.ai.domain.agent.ledger.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 单次工具调用账本。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ToolInvocation {

    private Long id;

    /** 所属 run */
    private Long runId;

    /** 来源 LLM 调用 */
    private Long llmInvocationId;

    /** 模型返回的 toolCallId */
    private String toolCallId;

    /**
     * 父 Agent 工具的 toolCallId（子 Agent 嵌套工具专用）。
     * 历史重放靠此字段还原 parentToolUseId 嵌套展示。
     */
    private String parentToolCallId;

    /** 子 Agent 运行时 id（可选，展示用） */
    private String subAgentId;

    /** 子 Agent 类型 */
    private String subAgentType;

    /** 子 Agent 任务短描述 */
    private String subAgentDescription;

    /**
     * 子 Agent 子会话 ID（派发开始时写入）。
     * <p>这是回放身份的账本事实，不能只依赖派发结束后的 observation JSON：
     * 子 Agent 运行期间 {@code toolResult} 仍为空，回放必须能从结构化列还原身份。</p>
     */
    private String childSessionId;

    /** 子 Agent 本轮 run 的 requestId（派发开始时写入）。 */
    private String childRequestId;

    /** 原始分发顺序 */
    private Integer dispatchIndex;

    /** 当前 agent 名称 */
    private String agentName;

    /** 当前步号 */
    private Integer stepNo;

    /** 工具名称 */
    private String toolName;

    /** local / mcp */
    private String toolProvider;

    /** 入参 JSON */
    private String inputJson;

    /**
     * 主智能体 observation（模型实际看到的紧凑文本，与 working_memory 一致）。
     * <p>可为 {@code null}；历史行可能只有该列，读取侧在 {@code toolResult} 为空时回落到它。</p>
     */
    private String llmObservation;

    /**
     * 工具完整结果 JSON（历史回放 / 前端卡片 / 右侧预览用）。
     * <p>可为 {@code null}（历史行通常为空），读取侧应回落到 {@code llmObservation}。
     * 后台 ACK 判定必须以该列的完整 JSON 为准：{@code llmObservation} 是投影后的紧凑文本，
     * 解析不出 {@code run_in_background} / {@code task_id}。</p>
     */
    private String toolResult;

    /**
     * 状态，取值见 {@code ExecutionLedgerConstants.STATUS_*}（RUNNING/SUCCESS/FAILED/STOPPED 等）。
     * <p>不允许写入未登记的整数；下游用 {@code STATUS_SUCCESS} 等常量比较，
     * null 或未知值会被视为「非成功」。</p>
     */
    private Integer status;

    /** 错误信息 */
    private String errorMsg;

    /** 开始时间 */
    private LocalDateTime startedAt;

    /** 结束时间 */
    private LocalDateTime finishedAt;

    /** 耗时 */
    private Long durationMs;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private Integer deleted;
}
