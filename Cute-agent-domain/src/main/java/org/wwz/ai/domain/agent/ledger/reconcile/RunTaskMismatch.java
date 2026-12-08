package org.wwz.ai.domain.agent.ledger.reconcile;

import lombok.Data;

/**
 * 「任务已终态、run 还 RUNNING」的窄看门狗行。
 */
@Data
public class RunTaskMismatch {

    private Long runId;
    private String requestId;
    private String sessionId;
    private String bootId;
    private String taskId;
    private String taskStatus;
    private String taskOutput;
    private String taskErrorMsg;
    private String parentSessionId;
    private String parentRequestId;
    private String parentToolUseId;
    private String agentId;
    private String childSessionId;
    private String rootSessionId;
}
