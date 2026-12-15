package org.wwz.ai.domain.agent.ledger;

import org.wwz.ai.domain.agent.ledger.model.ArtifactRecordCommand;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationSnapshotRecord;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;

import java.util.List;
import java.util.Map;

/**
 * 执行账本统一写入契约。
 */
public interface AgentExecutionRecorder {

    /**
     * 创建 run。返回新 run 的主键；以下情况返回 {@code null}：入参为 {@code null}、
     * {@code requestId} 或 {@code sessionId} 为空白、会话头解析失败、落库失败。
     * <p>{@code null} 表示 run 未成功建立（落库失败时实现会尽力把可能已写入的行补偿为失败终态），
     * 调用方不得直接拆箱，也不要把 {@code null} 当作有效 runId 继续写入子事实。</p>
     */
    Long createRun(DialogueRunStartRecord record);

    /**
     * 按主键读取 run。用于派发阶段校验准入阶段交来的 ledger run 身份，
     * 防止把不匹配的 runId 绑定到当前会话/请求。
     */
    DialogueRun queryRunById(Long runId);

    /**
     * 结束 run。账本写入异常 fail-open；时间线目录写入失败会抛出
     * {@code TimelineItemWriteException}，以便调用方回滚本次 Ledger 事务后补写终态。
     * <p>入参不完整（record / runId / requestId / status 为空）或 run 不存在时直接 no-op。</p>
     */
    void finishRun(DialogueRunFinishRecord record);

    /**
     * 目录事务失败回滚后的终态补偿：只结算 run / session，不写时间线目录。
     * 目录缺失仍可由历史投影按 Ledger 重建，不能让整条 run 永久停在 RUNNING。
     */
    void finishRunWithoutTimeline(DialogueRunFinishRecord record);

    /**
     * 创建 LLM 调用账本行。返回新行主键；入参为 {@code null}、{@code runId} 为空、
     * {@code agentName} 为空白或落库失败时返回 {@code null}。
     * 调用方不得直接拆箱；id 为 {@code null} 时后续 finish 会直接 no-op。
     */
    Long createLlmInvocation(LlmInvocationStartRecord record);

    /**
     * 结束 LLM 调用。普通账本异常 fail-open；时间线目录写入失败会抛出
     * {@code TimelineItemWriteException}，事务调用方应回滚。
     * <p>{@code llmInvocationId} 为空时直接 no-op。</p>
     */
    void finishLlmInvocation(LlmInvocationFinishRecord record);

    /**
     * 只结算 LLM 账本，不写时间线目录。用于目录写失败后的补偿。
     */
    void finishLlmInvocationWithoutTimeline(LlmInvocationFinishRecord record);

    /**
     * 批量创建工具调用账本行。
     * <p>返回值 key 为 {@code toolCallId}，value 为新建行的 {@code toolInvocationId}；
     * 入参为 {@code null}/空或 {@code runId} 为空时返回空 Map（绝不返回 {@code null}）。
     * 允许部分成功：{@code toolCallId} 为空的 item 会被跳过，单条写入失败也不会中断其余 item，
     * 因此返回 Map 可能小于 {@code record.getItems()}。调用方按键取值前必须先判空，
     * 不要假定每个 toolCallId 都存在。</p>
     */
    Map<String, Long> createToolInvocations(ToolInvocationBatchStartRecord record);

    /**
     * 只创建工具账本行，不写时间线目录。用于目录写失败后的补偿。
     */
    Map<String, Long> createToolInvocationsWithoutTimeline(ToolInvocationBatchStartRecord record);

    /**
     * 结束工具调用。普通账本异常 fail-open；时间线目录写入失败会抛出
     * {@code TimelineItemWriteException}，事务调用方应回滚。
     * <p>{@code toolInvocationId} 为空时直接 no-op；{@code finishedAt} 为 {@code null}
     * 表示 provisional 后台 ACK 写，此时行仍保持 RUNNING，不能当作已结算。</p>
     */
    void finishToolInvocation(ToolInvocationFinishRecord record);

    /**
     * 只结算工具账本，不写时间线目录。用于 HITL 关键事务或目录写失败后的补偿。
     */
    void finishToolInvocationWithoutTimeline(ToolInvocationFinishRecord record);

    /**
     * 更新运行中工具的结构化输出快照，不结算主账本行。
     */
    default void snapshotToolInvocation(ToolInvocationSnapshotRecord record) {
        // 兼容测试/轻量 recorder；生产实现会覆盖为持久化写入。
    }

    /**
     * 派发开始时把子会话身份绑定到父 Agent 卡。
     * <p>这是回放身份的结构化事实，必须在 child run 启动前写入；否则子 Agent 运行期间
     * {@code toolResult} 仍为空，刷新/重连后的回放卡只能落到「历史身份缺失」。
     * 只影响展示身份，写入失败不得阻断子 Agent 启动。</p>
     *
     * @return 受影响行数；0 表示父卡不存在、参数不完整或实现为 no-op
     */
    default int bindSubAgentChildIdentity(Long parentRunId,
                                          String parentToolCallId,
                                          String childSessionId,
                                          String childRequestId) {
        return 0;
    }

    /**
     * 写入产物。普通账本异常 fail-open；时间线目录写入失败会抛出
     * {@code TimelineItemWriteException}，事务调用方应回滚。
     * 适合请求收尾等不希望产物失败反噬主流程的场景；{@code fileName} 为空的记录会被跳过。
     */
    void recordArtifacts(List<ArtifactRecordCommand> records);

    /**
     * 写入产物，严格模式：批量插入行数少于待写入行数时抛出 {@link IllegalStateException}，
     * 其余异常同样向调用方传播。需要确保产物可回放时使用。
     */
    void recordArtifactsOrThrow(List<ArtifactRecordCommand> records);
}
