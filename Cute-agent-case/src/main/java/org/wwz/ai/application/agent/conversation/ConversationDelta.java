package org.wwz.ai.application.agent.conversation;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

/**
 * 会话行增量。
 *
 * <p>五种操作都只作用于已存在的行集合，不携带“怎么重建历史”的信息：
 * 重建永远由快照负责。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationDelta {

    public static final String OP_UPSERT_ROW = "upsertRow";
    public static final String OP_APPEND_TEXT = "appendText";
    public static final String OP_UPDATE_STATUS = "updateStatus";
    public static final String OP_REMOVE_ROW = "removeRow";
    public static final String OP_UPDATE_STATE = "updateState";

    private String op;

    /** {@code upsertRow} 使用。 */
    private ConversationRow row;

    /** 其余操作使用。 */
    private String rowId;

    /** {@code appendText} 使用：本次新增文本。 */
    private String text;

    /** {@code updateStatus} 使用。 */
    private ConversationRowStatus status;

    /**
     * {@code updateState} 使用：字段级整体替换，客户端不做深合并。
     *
     * <p>只有 state 真正变化时才发，正文增量不携带这个字段。</p>
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private ConversationSessionState state;
}
