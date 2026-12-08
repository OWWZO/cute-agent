package org.wwz.ai.domain.agent.runtime.settlement;

import lombok.Builder;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;

/**
 * 一次终态结算请求。所有字段都允许为空：结算方按 requestId → runId 自行解析，
 * 解析不到就只做能做的部分（关闭子行、释放 claim），不抛异常。
 *
 * @param runId        已知 run 主键（可空）
 * @param requestId    run 的 requestId（优先用它对账）
 * @param sessionId    会话 id（释放 inbox / 工作记忆重放）
 * @param status       目标状态（ExecutionLedgerConstants.STATUS_*）
 * @param errorCode    终态原因码（TASK_STOP / USER_STOP / PARENT_CANCELLED / SERVER_RESTART）
 * @param errorMsg     用户可见错误信息
 * @param summary      终态摘要
 * @param taskId       后台任务 id（有则通知父会话）
 * @param rootSessionId 树根会话（通知用）
 * @param dependencies 运行时依赖（通知用，可空）
 * @param replayWorkingMemory 是否允许从账本重放工作记忆。立即停止路径应为 false：
 *        worker 没被中断，它自己的收尾 append 还在后面，抢先重放会造成重复消息。
 *        看门狗 / 历史修复路径应为 true（执行体已确认不在）。
 */
@Builder
public record SettlementRequest(Long runId,
                                String requestId,
                                String sessionId,
                                int status,
                                String errorCode,
                                String errorMsg,
                                String summary,
                                String taskId,
                                String rootSessionId,
                                CuteRuntimeDependencies dependencies,
                                boolean replayWorkingMemory) {
}
