package org.wwz.ai.trigger.http.agent.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * AskUserQuestion 待办响应（pending 接口与 bootstrap 共用）。
 * 字段集与 AskUserQuestionObservationSupport.toClientPayload 一致；
 * questions 是工具自有问题结构，原样承载不二次建模。
 * null 字段省略（此前 Map 版显式下发 null，客户端按缺失处理等价）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AskUserPendingRespVO {

    private String messageType;

    private String questionId;

    private String sessionId;

    private String requestId;

    private String toolCallId;

    /** 客户端卡片状态（pending / answered / timeout / cancelled / failed / unknown）。 */
    private String status;

    /** 持久化原始状态。 */
    private String persistenceStatus;

    private List<Map<String, Object>> questions;

    private Map<String, String> answers;

    private String expiresAt;

    private String resumeRequestId;

    /** MCP 输入来源时为 MCP_INPUT_REQUIRED，并带 mcpId / toolName。 */
    private String sourceType;

    private String mcpId;

    private String toolName;
}
