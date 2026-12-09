package org.wwz.ai.application.agent.conversation;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

/**
 * 会话行增量。
 *
 * <p>四种操作都只作用于已存在的行集合，不携带“怎么重建历史”的信息：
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

    private String op;

    /** {@code upsertRow} 使用。 */
    private ConversationRow row;

    /** 其余操作使用。 */
    private String rowId;

    /** {@code appendText} 使用：本次新增文本。 */
    private String text;

    /** {@code updateStatus} 使用。 */
    private ConversationRowStatus status;
}
