package org.wwz.ai.trigger.http.agent.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 命令对账单条结果：ACK 丢失后客户端凭 commandId 查询服务端是否已接受。
 * 未接受时只有 commandId + accepted=false；已接受带 requestId，
 * 已落账本的再带 run status。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CommandReconcileItemRespVO {

    private String commandId;

    private Boolean accepted;

    private String requestId;

    /** Execution Ledger run 状态码；仅已落账本时下发。 */
    private Integer status;
}
