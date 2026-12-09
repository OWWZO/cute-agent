package org.wwz.ai.domain.agent.rag.model.chatmodel;

import lombok.Data;

import java.io.Serializable;

/**
 * 问数模型关系。
 * <p>描述两个模型之间可用的列级连接条件，供 {@code get_model_schema} 生成
 * 可直接照抄的 JOIN 提示，也供 {@code run_sql} 做 JOIN 白名单校验。</p>
 */
@Data
public class ChatModelRelation implements Serializable {
    private static final long serialVersionUID = 5531728064216382987L;
    private Long id;
    private String fromModel;
    private String fromColumn;
    private String toModel;
    private String toColumn;
    /** many_to_one / one_to_many / one_to_one。 */
    private String joinType;
    private String description;
}
