package org.wwz.ai.trigger.http.agent.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 计划批准待办响应（pending 接口与 bootstrap 共用）。
 * 字段集与 PlanApprovalObservationSupport.toClientPayload 一致；
 * planFilePath 只暴露逻辑文件名，不回传服务器落盘路径。
 * null 字段省略（此前 Map 版显式下发 null，客户端按缺失处理等价）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PlanApprovalPendingRespVO {

    private String messageType;

    private String approvalId;

    private String sessionId;

    private String requestId;

    private String toolCallId;

    private String planContent;

    private String planFilePath;

    /** 客户端卡片状态（pending / decided / timeout / cancelled）。 */
    private String status;

    /** 持久化原始状态。 */
    private String persistenceStatus;

    private String expiresAt;

    private String resumeRequestId;

    /** 已决策时下发。 */
    private Boolean approved;

    private String feedback;

    private String editedPlanContent;
}
