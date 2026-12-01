package org.wwz.ai.domain.agent.ledger.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 结束 LLM 调用的命令对象。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LlmInvocationFinishRecord {

    private Long llmInvocationId;

    private String requestId;

    private String sessionId;

    private Integer status;

    private String responseText;

    /** 模型原生 CoT */
    private String reasoningContent;

    /** Responses 隐藏续接状态；Chat Completions 为 null */
    private String providerStateJson;

    private Integer toolCallCount;

    /** 1-based 重试次数；重试发生在同一行内，不另起 invocation 行 */
    private Integer retryAttempt;

    private Integer promptTokens;

    private Integer completionTokens;

    private Integer totalTokens;

    private Integer cachedPromptTokens;

    /** 缓存写入 prompt token；null=上游未上报，0=上报为 0 */
    private Integer cacheWritePromptTokens;

    private Integer promptTextTokens;

    private Integer promptAudioTokens;

    private Integer promptImageTokens;

    private Integer completionTextTokens;

    private Integer completionAudioTokens;

    private Integer reasoningTokens;

    private String finishReason;

    /** structured provider failure code */
    private String failureCode;

    /** 失败阶段：BEFORE_FIRST_TOKEN / AFTER_FIRST_TOKEN / STREAM_COMPLETED */
    private String failureStage;

    /** provider 侧 request id，便于与上游日志对账 */
    private String providerRequestId;

    private String errorMsg;

    /** 首个流式有效增量到达时间；非流式或未观测到增量为空 */
    private LocalDateTime firstTokenAt;

    /** 最后一个流式增量到达时间 */
    private LocalDateTime lastChunkAt;

    /** 观察到的流式分片数量 */
    private Integer chunkCount;

    /** 是否观察到完整流结束事件 */
    private Integer streamCompleted;

    /** 是否观察到工具调用增量 */
    private Integer toolCallStarted;

    /** 已观察到的部分工具参数长度 */
    private Integer partialArgumentsLength;

    private LocalDateTime finishedAt;

    private String cacheStatus;

    private String cacheRiskFlags;
}

