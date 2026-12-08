package org.wwz.ai.domain.agent.runtime.cancel;

import lombok.Builder;

/**
 * 统一停止请求。
 *
 * @param scope     停止范围
 * @param reason    原因码
 * @param sessionId 目标 run 的会话（ROOT 用）
 * @param requestId 目标 run 的 requestId（ROOT/已解析到任务时用）
 * @param agentId   目标子 Agent id（TaskStop 用）
 * @param taskId    目标后台任务 id（用于终态通知）
 */
@Builder
public record CancelRequest(CancelScope scope,
                            CancelReason reason,
                            String sessionId,
                            String requestId,
                            String agentId,
                            String taskId) {
}
