package org.wwz.ai.trigger.http.agent.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 命令 ACK 响应（入站提交 / inject / 冲突 / 注入失败共用同一形状）。
 *
 * <p>字段按协议版本与结果裁剪：旧协议只下发 accepted + 身份字段，
 * 协议 v1 才带 mode / retryable / duplicate 等；不下发的字段为 null
 * 并由 {@link JsonInclude.Include#NON_NULL} 省略，与此前 Map 版
 * putIfNotNull 的 wire 语义一致（唯一变化：注入失败时 activeRequestId
 * 为 null 不再显式下发，客户端按缺失处理）。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AgentCommandAckRespVO {

    private Boolean accepted;

    private String sessionId;

    private String requestId;

    private String commandId;

    /** 入站裁决模式（new_run / queued / held / injected / inject_failed 等）。 */
    private String mode;

    /**
     * 统一 ACK 状态：accepted / duplicate / stale / noop / rejected / failed。
     * 新前端以此回收乐观命令；mode 保留兼容。旧协议不下发（为 null 时省略）。
     */
    private String status;

    /** status 非 accepted 时的具体原因码，见 CommandAckReason。 */
    private String reasonCode;

    private String activeRequestId;

    /** 冲突时占用会话的活跃 session（子会话场景）。 */
    private String activeSessionId;

    private String clientMessageId;

    private String inboxItemId;

    private Boolean retryable;

    private Boolean duplicate;

    private Boolean queued;

    private Boolean held;

    private Boolean wakeScheduled;

    private String message;
}
