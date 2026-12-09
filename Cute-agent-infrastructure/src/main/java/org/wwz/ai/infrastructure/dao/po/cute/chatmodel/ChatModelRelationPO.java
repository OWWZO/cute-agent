package org.wwz.ai.infrastructure.dao.po.cute.chatmodel;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 问数模型关系持久化对象。
 * <p>一条记录表示两个模型之间一条可用于 JOIN 的列级关系。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("chat_model_relation")
public class ChatModelRelationPO implements Serializable {

    private static final long serialVersionUID = 5531728064216382987L;

    private Long id;
    private String fromModel;
    private String fromColumn;
    private String toModel;
    private String toColumn;
    /** many_to_one / one_to_many / one_to_one。 */
    private String joinType;
    private String description;
    /** 1 启用 / 0 停用。 */
    private Integer enabled;
}
