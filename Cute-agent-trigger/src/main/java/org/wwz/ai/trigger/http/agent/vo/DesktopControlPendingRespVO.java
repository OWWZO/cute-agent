package org.wwz.ai.trigger.http.agent.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 桌面控制待办响应（pending 接口与 bootstrap 共用）。
 * 字段集与 DesktopControlObservationSupport.toClientPayload 一致；
 * null 字段省略（此前 Map 版显式下发 null，客户端按缺失处理等价）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DesktopControlPendingRespVO {

    private String messageType;

    private String controlId;

    private String sessionId;

    private String requestId;

    private String toolCallId;

    private String reason;

    private String streamUrl;

    private Double holdUntil;

    /** 客户端卡片状态（pending / completed / cancelled）。 */
    private String status;

    /** 持久化原始状态。 */
    private String persistenceStatus;

    private String resumeRequestId;
}
