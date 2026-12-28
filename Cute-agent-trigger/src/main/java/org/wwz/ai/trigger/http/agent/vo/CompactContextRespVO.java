package org.wwz.ai.trigger.http.agent.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.wwz.ai.application.agent.conversation.ConversationSessionState;

/**
 * 手动压缩上下文返回。before/after 只计消息链 token；
 * contextUsage 是重算后的整包占用估算（固定段沿用上一份、对话段换新估算），
 * 与投影 updateState 增量里的是同一份。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CompactContextRespVO {

    private String sessionId;

    /** 是否真的压缩了；无操作/失败为 false，reason 说明原因。 */
    private boolean compacted;

    private String strategy;

    private int beforeTokens;

    private int afterTokens;

    private String reason;

    private ConversationSessionState.ContextUsage contextUsage;
}
