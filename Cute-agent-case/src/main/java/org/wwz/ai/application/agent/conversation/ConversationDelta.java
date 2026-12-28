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

    /** appendText 目标字段：缺省（旧帧）等价 text。 */
    public static final String FIELD_TEXT = "text";
    /** appendText 目标字段：工具行入参预览，前端拼到 inputText。 */
    public static final String FIELD_INPUT_TEXT = "inputText";

    private String op;

    /** {@code upsertRow} 使用。 */
    private ConversationRow row;

    /** 其余操作使用。 */
    private String rowId;

    /** {@code appendText} 使用：本次新增文本。 */
    private String text;

    /**
     * {@code appendText} 目标字段名（{@code text} / {@code inputText}）。
     * 缺省为 text 兼容旧帧；未知 field 客户端丢弃文本但推进水位，
     * 终态 upsert 收口，不炸不断链。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String field;

    /** {@code appendText(inputText)} 随帧更新的未截断计数，与行 payload 同名。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean inputTruncated;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer inputLength;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer inputBodyLength;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer inputLineCount;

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
