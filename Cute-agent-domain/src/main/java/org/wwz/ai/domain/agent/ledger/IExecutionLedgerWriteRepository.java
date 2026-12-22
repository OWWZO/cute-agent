package org.wwz.ai.domain.agent.ledger;

import org.wwz.ai.domain.agent.ledger.entity.ArtifactRecord;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.entity.ToolInvocation;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionUpsertRecord;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Phase 1 执行账本写仓储端口。
 * 仅暴露当前 Recorder 所需的领域级写操作，屏蔽底层 DAO 细节。
 */
public interface IExecutionLedgerWriteRepository {

    /** 写端口上 run 扫描的硬上限：该查询只服务会话标题恢复等小规模用途。 */
    int DEFAULT_RUN_SCAN_LIMIT = 100;

    /**
     * 普通插入 run，返回受影响行数。request_id/run_uid 唯一索引负责最后一道并发保护；
     * 调用方必须先按 requestId 查询并校验既有身份，只有确认不存在时才调用本方法。
     */
    int insertRun(DialogueRun run);

    /** 未命中返回 {@code null}。 */
    DialogueSession querySessionBySessionId(String sessionId);

    DialogueRun queryRunById(Long runId);

    /** 未命中返回 {@code null}。 */
    DialogueRun queryRunByRequestId(String requestId);

    List<LlmInvocation> queryLlmInvocationsByRunId(Long runId);

    List<ToolInvocation> queryToolInvocationsByRunId(Long runId);

    List<ArtifactRecord> queryArtifactsByRunId(Long runId);

    /**
     * 写入 run 终态。返回受影响行数：0 表示该 run 已是终态（陈旧/重复回调），调用方不应再累加会话计数。
     */
    int updateRunFinish(DialogueRun run);

    void upsertSession(DialogueSessionUpsertRecord record);

    /**
     * 仅当会话行不存在时插入；已存在时保持原行完全不变。
     * <p>用于子会话身份建行：调用方不能先查询再插入，否则并发派发会在两次查询之间
     * 都判定“不存在”，后续全量 upsert 会覆盖 run_count 与身份列。实现必须依赖
     * {@code session_id} 唯一键做原子插入，冲突时 no-op。</p>
     */
    void insertSessionIfAbsent(DialogueSessionUpsertRecord record);

    /**
     * 只更新会话偏好列（model / thinking / thinking_effort / collaboration_mode）。
     * <p>与 {@link #upsertSession} 的区别：那个会整行覆盖 title/status/run_count 等列，
     * 传入 null 就把库里的值清空；本方法只碰偏好列，null 表示「不清空」。</p>
     */
    void updateSessionPreferences(String sessionId,
                                  String model,
                                  Boolean thinking,
                                  String thinkingEffort,
                                  String collaborationMode);

    /**
     * 首次绑定时写入主 Agent 与提示词快照。
     * <p>已有值不会被覆盖，保证同一会话的模式和 system 前缀稳定。</p>
     */
    void updateSessionRuntimeBinding(String sessionId,
                                     String mainAgentKey,
                                     String collaborationMode,
                                     String promptVersion,
                                     String promptHash,
                                     String promptSnapshot);

    /**
     * run 启动：会话 run_count 原子 +1（行不存在则新建），不做读-改-写。
     */
    void upsertSessionOnRunStart(DialogueSessionUpsertRecord record);

    /**
     * AI 标题写回。只覆盖 {@code default/first_input}，且要求首轮 requestId 仍是当前最新 run。
     *
     * @return 受影响行数；0 表示被来源守卫或 requestId 守卫拒绝
     */
    int updateSessionGeneratedTitle(String sessionId,
                                    String requestId,
                                    String title,
                                    LocalDateTime generatedAt);

    /** 用户重命名：写入 {@code custom}，覆盖任何来源。 */
    int updateSessionCustomTitle(String sessionId, String title);

    /** 置顶/取消置顶：pinnedAt 非空为置顶时刻，null 为取消。返回受影响行数。 */
    default int updateSessionPinnedAt(String sessionId, LocalDateTime pinnedAt) {
        throw new UnsupportedOperationException("updateSessionPinnedAt");
    }

    /** 软删除会话（deleted=1）。返回受影响行数；已删/不存在为 0。 */
    default int softDeleteSession(String sessionId) {
        throw new UnsupportedOperationException("softDeleteSession");
    }

    /**
     * 撤销一轮：软删除该 turn 的时间线、run 行，并从剩余 run 重算会话汇总。
     * 调用方必须先确认这是最后一轮且 run 已结束。
     */
    int rewindTurn(String sessionId, String turnId);

    /**
     * 对会话行加行锁，串行化撤销与新 run 创建；返回 false 表示会话不存在或已删除。
     * 必须与后续读写处于同一事务。
     */
    boolean lockSessionForRewind(String sessionId);

    /**
     * run 结束：按终态原子累加 finished/failed 计数。
     *
     * @return 受影响行数：0 表示会话行不存在或已删除（计数未更新），1 表示已更新
     */
    int updateSessionRunFinish(String sessionId,
                               int status,
                               String latestSummaryText,
                               int finishedDelta,
                               int failedDelta,
                               LocalDateTime lastActiveAt);

    /**
     * 兼容旧调用方：只取前 {@value #DEFAULT_RUN_SCAN_LIMIT} 条 run。
     * <p>需要更多数据请走读仓储的分页接口；写端口不提供无界扫描。</p>
     */
    default List<DialogueRunView> queryRunsBySessionId(String sessionId) {
        return queryRunsBySessionId(sessionId, DEFAULT_RUN_SCAN_LIMIT);
    }

    /**
     * 按会话读取 run 视图，最多 {@code limit} 行（{@code limit <= 0} 取默认值，
     * 且实现最多放大到 {@value #DEFAULT_RUN_SCAN_LIMIT}）。
     */
    List<DialogueRunView> queryRunsBySessionId(String sessionId, int limit);

    void insertLlmInvocation(LlmInvocation invocation);

    LlmInvocation queryLlmInvocationById(Long invocationId);

    void updateLlmInvocationFinish(LlmInvocation invocation);

    /**
     * 结算补终态：只更新 {@code status=RUNNING AND finished_at IS NULL} 的行。
     * <p>停止结算与看门狗用它关闭残留的 LLM 行，重复调用返回 0。</p>
     */
    int updateLlmInvocationReconcileFinish(LlmInvocation invocation);

    void insertToolInvocation(ToolInvocation invocation);

    ToolInvocation queryToolInvocationById(Long invocationId);

    ToolInvocation queryToolInvocation(Long runId, String toolCallId);

    /**
     * 批量写入工具调用预登记行，成功时把生成主键回填到每个 {@link ToolInvocation#getId()}。
     * <p>实现必须使用单条多值 INSERT，不得退化为逐条写入；单条语句整体失败（如唯一键冲突）时
     * 不插入任何行，调用方可回退到 {@link #insertToolInvocation(ToolInvocation)} 逐条补偿。</p>
     *
     * @return 实际插入行数
     */
    int batchInsertToolInvocations(List<ToolInvocation> invocations);

    /**
     * 结算工具调用终态。守卫与 {@code IExecutionLedgerReconcileRepository#updateToolInvocationFinish}
     * 一致（仅更新 {@code status=RUNNING AND finished_at IS NULL} 的行），返回受影响行数。
     *
     * @return 0 表示该调用已结算过（重复/迟到回调）或不存在，调用方据此保证幂等；
     *         返回类型与 reconcile 端口一致，使单一适配器可以同时实现两个端口
     */
    int updateToolInvocationFinish(ToolInvocation invocation);

    /**
     * 派发开始时把子会话身份写回父卡。
     * <p>只服务展示身份，不参与主流程事务；默认 no-op 兼容轻量/测试实现。
     * 实现必须幂等：已有身份不被覆盖，仅补写空值。</p>
     *
     * @return 受影响行数；0 表示父卡不存在或已软删
     */
    default int updateToolInvocationChildIdentity(Long runId,
                                                  String toolCallId,
                                                  String childSessionId,
                                                  String childRequestId) {
        return 0;
    }

    int batchInsertArtifacts(List<ArtifactRecord> records);

    void bumpSessionEventSeq(String sessionId, long eventSeq);

    /**
     * 在会话级 timeline 高水位上原子预留 {@code count} 个排序位置。
     *
     * @return 本次预留区间的第一个 order_key
     */
    long allocateTimelineOrder(String sessionId, int count);
}
